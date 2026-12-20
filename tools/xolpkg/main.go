// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors

// xolpkg is a tiny, dependency-free package browser for Ubuntu repositories (including
// ports.ubuntu.com for ARM). It reads the real Packages indexes, so it shows exactly what
// apt would see, and can download .deb files with SHA256 + size verification.
//
// It does NOT replace apt: Release-file signatures are not checked here. Use apt for
// signed installs and xolpkg for searching, inspecting and fetching.
package main

import (
	"bufio"
	"compress/gzip"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"io"
	"net/http"
	"os"
	"path"
	"path/filepath"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"time"
)

const version = "1.0.0"

// Pkg is one stanza of a Packages file.
type Pkg map[string]string

type config struct {
	mirror     string
	suite      string
	arch       string
	components []string
	cache      string
}

func main() {
	if len(os.Args) < 2 {
		usage()
		os.Exit(2)
	}
	cfg := loadConfig()
	var err error
	switch os.Args[1] {
	case "update":
		err = cmdUpdate(cfg)
	case "search":
		err = cmdSearch(cfg, os.Args[2:])
	case "show":
		err = cmdShow(cfg, os.Args[2:])
	case "get":
		err = cmdGet(cfg, os.Args[2:])
	case "sources":
		fmt.Printf("mirror:     %s\nsuite:      %s\narch:       %s\ncomponents: %s\ncache:      %s\n",
			cfg.mirror, cfg.suite, cfg.arch, strings.Join(cfg.components, " "), cfg.cache)
	case "version", "-v", "--version":
		fmt.Println("xolpkg", version)
	case "help", "-h", "--help":
		usage()
	default:
		usage()
		os.Exit(2)
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "xolpkg:", err)
		os.Exit(1)
	}
}

func usage() {
	fmt.Print(`xolpkg ` + version + ` - browse and fetch packages from the Ubuntu (ports) repository

  xolpkg update               download the Packages indexes
  xolpkg search <words...>    find packages (all words must match name or description)
  xolpkg show <package>       print the package record
  xolpkg get <package> [dir]  download the .deb (verified); install with: dpkg -i <file>
  xolpkg sources              show mirror, suite, architecture
  xolpkg version

Environment: XOLPKG_MIRROR, XOLPKG_SUITE, XOLPKG_ARCH, XOLPKG_CACHE
`)
}

// ------------------------------------------------------------------ config

func loadConfig() config {
	c := config{
		mirror:     "http://ports.ubuntu.com/ubuntu-ports",
		components: []string{"main", "universe", "restricted", "multiverse"},
	}
	switch runtime.GOARCH {
	case "arm64":
		c.arch = "arm64"
	case "arm":
		c.arch = "armhf"
	case "amd64":
		c.arch = "amd64"
		c.mirror = "http://archive.ubuntu.com/ubuntu"
	default:
		c.arch = runtime.GOARCH
	}

	// Follow the system's apt configuration when present (the app writes it from xol.properties).
	if f, err := os.Open("/etc/apt/sources.list.d/ubuntu.sources"); err == nil {
		sc := bufio.NewScanner(f)
		for sc.Scan() {
			line := strings.TrimSpace(sc.Text())
			switch {
			case strings.HasPrefix(line, "URIs:"):
				c.mirror = strings.TrimSpace(strings.TrimPrefix(line, "URIs:"))
			case strings.HasPrefix(line, "Suites:"):
				if fs := strings.Fields(strings.TrimPrefix(line, "Suites:")); len(fs) > 0 {
					c.suite = fs[0]
				}
			case strings.HasPrefix(line, "Components:"):
				if fs := strings.Fields(strings.TrimPrefix(line, "Components:")); len(fs) > 0 {
					c.components = fs
				}
			}
		}
		f.Close()
	}
	if c.suite == "" {
		c.suite = osReleaseCodename()
	}
	if v := os.Getenv("XOLPKG_MIRROR"); v != "" {
		c.mirror = v
	}
	if v := os.Getenv("XOLPKG_SUITE"); v != "" {
		c.suite = v
	}
	if v := os.Getenv("XOLPKG_ARCH"); v != "" {
		c.arch = v
	}
	c.mirror = strings.TrimRight(c.mirror, "/")
	c.cache = os.Getenv("XOLPKG_CACHE")
	if c.cache == "" {
		home, _ := os.UserHomeDir()
		c.cache = filepath.Join(home, ".cache", "xolpkg")
	}
	return c
}

func osReleaseCodename() string {
	b, err := os.ReadFile("/etc/os-release")
	if err == nil {
		for _, l := range strings.Split(string(b), "\n") {
			if strings.HasPrefix(l, "VERSION_CODENAME=") {
				return strings.Trim(strings.TrimPrefix(l, "VERSION_CODENAME="), `"`)
			}
		}
	}
	return "noble"
}

func (c config) pockets() []string {
	return []string{c.suite, c.suite + "-updates", c.suite + "-security", c.suite + "-backports"}
}

func (c config) indexFile(pocket, comp string) string {
	return filepath.Join(c.cache, fmt.Sprintf("%s_%s_%s.gz", pocket, comp, c.arch))
}

// ------------------------------------------------------------------ network

var client = &http.Client{Timeout: 120 * time.Second}

func httpGet(url string) (*http.Response, error) {
	req, err := http.NewRequest("GET", url, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", "xolpkg/"+version)
	resp, err := client.Do(req)
	if err != nil {
		return nil, err
	}
	if resp.StatusCode != http.StatusOK {
		resp.Body.Close()
		return nil, fmt.Errorf("%s: HTTP %d", url, resp.StatusCode)
	}
	return resp, nil
}

func cmdUpdate(c config) error {
	if err := os.MkdirAll(c.cache, 0o755); err != nil {
		return err
	}
	ok := 0
	for _, pocket := range c.pockets() {
		for _, comp := range c.components {
			url := fmt.Sprintf("%s/dists/%s/%s/binary-%s/Packages.gz", c.mirror, pocket, comp, c.arch)
			fmt.Printf("Get %s/%s ... ", pocket, comp)
			if err := download(url, c.indexFile(pocket, comp)); err != nil {
				fmt.Println("skipped:", err)
				continue
			}
			ok++
			fmt.Println("ok")
		}
	}
	if ok == 0 {
		return fmt.Errorf("no index could be downloaded from %s (offline or wrong mirror?)", c.mirror)
	}
	return nil
}

func download(url, dest string) error {
	resp, err := httpGet(url)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	tmp := dest + ".part"
	f, err := os.Create(tmp)
	if err != nil {
		return err
	}
	if _, err := io.Copy(f, resp.Body); err != nil {
		f.Close()
		os.Remove(tmp)
		return err
	}
	if err := f.Close(); err != nil {
		return err
	}
	return os.Rename(tmp, dest)
}

// ------------------------------------------------------------------ index

// parsePackages reads Packages stanzas from r.
func parsePackages(r io.Reader) []Pkg {
	var out []Pkg
	cur := Pkg{}
	lastKey := ""
	sc := bufio.NewScanner(r)
	sc.Buffer(make([]byte, 1024*1024), 16*1024*1024)
	flush := func() {
		if cur["Package"] != "" {
			out = append(out, cur)
		}
		cur = Pkg{}
		lastKey = ""
	}
	for sc.Scan() {
		line := sc.Text()
		if line == "" {
			flush()
			continue
		}
		if line[0] == ' ' || line[0] == '\t' {
			if lastKey != "" {
				cur[lastKey] += "\n" + strings.TrimSpace(line)
			}
			continue
		}
		i := strings.IndexByte(line, ':')
		if i <= 0 {
			continue
		}
		lastKey = line[:i]
		cur[lastKey] = strings.TrimSpace(line[i+1:])
	}
	flush()
	return out
}

// loadIndex returns the newest version of every package across all pockets.
func loadIndex(c config) (map[string]Pkg, error) {
	best := map[string]Pkg{}
	found := false
	for _, pocket := range c.pockets() {
		for _, comp := range c.components {
			f, err := os.Open(c.indexFile(pocket, comp))
			if err != nil {
				continue
			}
			zr, err := gzip.NewReader(f)
			if err != nil {
				f.Close()
				continue
			}
			found = true
			for _, p := range parsePackages(zr) {
				name := p["Package"]
				if old, ok := best[name]; !ok || compareVersions(p["Version"], old["Version"]) >= 0 {
					best[name] = p
				}
			}
			f.Close()
		}
	}
	if !found {
		return nil, fmt.Errorf("no package index yet - run: xolpkg update")
	}
	return best, nil
}

// ------------------------------------------------------------------ commands

func cmdSearch(c config, words []string) error {
	if len(words) == 0 {
		return fmt.Errorf("usage: xolpkg search <words...>")
	}
	idx, err := loadIndex(c)
	if err != nil {
		return err
	}
	var hits []Pkg
	for _, p := range idx {
		hay := strings.ToLower(p["Package"] + " " + p["Description"])
		match := true
		for _, w := range words {
			if !strings.Contains(hay, strings.ToLower(w)) {
				match = false
				break
			}
		}
		if match {
			hits = append(hits, p)
		}
	}
	first := strings.ToLower(words[0])
	sort.Slice(hits, func(i, j int) bool {
		pi := strings.HasPrefix(hits[i]["Package"], first)
		pj := strings.HasPrefix(hits[j]["Package"], first)
		if pi != pj {
			return pi
		}
		return hits[i]["Package"] < hits[j]["Package"]
	})
	const limit = 50
	for n, p := range hits {
		if n == limit {
			fmt.Printf("... %d more (narrow your search)\n", len(hits)-limit)
			break
		}
		desc := p["Description"]
		if i := strings.IndexByte(desc, '\n'); i >= 0 {
			desc = desc[:i]
		}
		fmt.Printf("%s (%s) - %s\n", p["Package"], p["Version"], desc)
	}
	if len(hits) == 0 {
		fmt.Println("no matches")
	}
	return nil
}

func cmdShow(c config, args []string) error {
	if len(args) != 1 {
		return fmt.Errorf("usage: xolpkg show <package>")
	}
	idx, err := loadIndex(c)
	if err != nil {
		return err
	}
	p, ok := idx[args[0]]
	if !ok {
		return fmt.Errorf("package %q not found for %s/%s", args[0], c.suite, c.arch)
	}
	for _, k := range []string{"Package", "Version", "Architecture", "Section", "Maintainer", "Installed-Size",
		"Depends", "Recommends", "Homepage", "Filename", "Size", "SHA256", "Description"} {
		if v, ok := p[k]; ok {
			fmt.Printf("%s: %s\n", k, v)
		}
	}
	return nil
}

func cmdGet(c config, args []string) error {
	if len(args) < 1 || len(args) > 2 {
		return fmt.Errorf("usage: xolpkg get <package> [dir]")
	}
	idx, err := loadIndex(c)
	if err != nil {
		return err
	}
	p, ok := idx[args[0]]
	if !ok {
		return fmt.Errorf("package %q not found for %s/%s", args[0], c.suite, c.arch)
	}
	dir := "."
	if len(args) == 2 {
		dir = args[1]
	}
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return err
	}
	dest := filepath.Join(dir, path.Base(p["Filename"]))
	url := c.mirror + "/" + p["Filename"]
	fmt.Printf("Get %s\n", url)
	if err := fetchVerified(url, dest, p["SHA256"], p["Size"]); err != nil {
		return err
	}
	fmt.Println("saved", dest, "(sha256 verified)")
	return nil
}

func fetchVerified(url, dest, wantSHA, wantSize string) error {
	resp, err := httpGet(url)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	tmp := dest + ".part"
	f, err := os.Create(tmp)
	if err != nil {
		return err
	}
	h := sha256.New()
	n, err := io.Copy(io.MultiWriter(f, h), resp.Body)
	f.Close()
	if err != nil {
		os.Remove(tmp)
		return err
	}
	if wantSize != "" {
		if sz, e := strconv.ParseInt(wantSize, 10, 64); e == nil && sz != n {
			os.Remove(tmp)
			return fmt.Errorf("size mismatch: index says %d bytes, got %d", sz, n)
		}
	}
	if wantSHA != "" && !strings.EqualFold(hex.EncodeToString(h.Sum(nil)), wantSHA) {
		os.Remove(tmp)
		return fmt.Errorf("SHA256 mismatch for %s", path.Base(dest))
	}
	return os.Rename(tmp, dest)
}

// ------------------------------------------------------------------ Debian version order

func isDigit(b byte) bool { return b >= '0' && b <= '9' }
func isAlpha(b byte) bool { return (b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') }

func order(b byte) int {
	switch {
	case isDigit(b):
		return 0
	case isAlpha(b):
		return int(b)
	case b == '~':
		return -1
	default:
		return int(b) + 256
	}
}

func verrevcmp(a, b string) int {
	i, j := 0, 0
	for i < len(a) || j < len(b) {
		firstDiff := 0
		for (i < len(a) && !isDigit(a[i])) || (j < len(b) && !isDigit(b[j])) {
			ac, bc := 0, 0
			if i < len(a) {
				ac = order(a[i])
			}
			if j < len(b) {
				bc = order(b[j])
			}
			if ac != bc {
				return ac - bc
			}
			i++
			j++
		}
		for i < len(a) && a[i] == '0' {
			i++
		}
		for j < len(b) && b[j] == '0' {
			j++
		}
		for i < len(a) && isDigit(a[i]) && j < len(b) && isDigit(b[j]) {
			if firstDiff == 0 {
				firstDiff = int(a[i]) - int(b[j])
			}
			i++
			j++
		}
		if i < len(a) && isDigit(a[i]) {
			return 1
		}
		if j < len(b) && isDigit(b[j]) {
			return -1
		}
		if firstDiff != 0 {
			return firstDiff
		}
	}
	return 0
}

func splitVersion(v string) (epoch int, upstream, revision string) {
	if i := strings.IndexByte(v, ':'); i >= 0 {
		epoch, _ = strconv.Atoi(v[:i])
		v = v[i+1:]
	}
	if i := strings.LastIndexByte(v, '-'); i >= 0 {
		return epoch, v[:i], v[i+1:]
	}
	return epoch, v, ""
}

// compareVersions follows dpkg's ordering: negative, zero or positive like strcmp.
func compareVersions(a, b string) int {
	ea, ua, ra := splitVersion(a)
	eb, ub, rb := splitVersion(b)
	if ea != eb {
		return ea - eb
	}
	if c := verrevcmp(ua, ub); c != 0 {
		return c
	}
	return verrevcmp(ra, rb)
}
