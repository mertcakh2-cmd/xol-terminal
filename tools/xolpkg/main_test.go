// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Xol Terminal Authors
package main

import (
	"strings"
	"testing"
)

func TestCompareVersions(t *testing.T) {
	cases := []struct {
		a, b string
		want int // sign
	}{
		{"1.0", "1.0", 0},
		{"1.0", "1.1", -1},
		{"1.10", "1.9", 1},
		{"1.0~rc1", "1.0", -1},
		{"1:0.1", "9.9", 1},
		{"2.0-1ubuntu1", "2.0-1ubuntu2", -1},
		{"2.0-1ubuntu1.1", "2.0-1ubuntu1", 1},
		{"1.0+dfsg-1", "1.0-1", 1},
		{"0.9.0-3build1", "0.9.0-3", 1},
	}
	for _, c := range cases {
		got := compareVersions(c.a, c.b)
		sign := 0
		if got > 0 {
			sign = 1
		} else if got < 0 {
			sign = -1
		}
		if sign != c.want {
			t.Errorf("compareVersions(%q,%q) = %d, want sign %d", c.a, c.b, got, c.want)
		}
	}
}

func TestParsePackages(t *testing.T) {
	in := `Package: hello
Version: 2.10-3build1
Architecture: arm64
Filename: pool/main/h/hello/hello_2.10-3build1_arm64.deb
Size: 1234
SHA256: abc
Description: example package
 with a second line

Package: bash
Version: 5.2.21-2ubuntu4
Description: GNU Bourne Again SHell
`
	pk := parsePackages(strings.NewReader(in))
	if len(pk) != 2 {
		t.Fatalf("got %d packages, want 2", len(pk))
	}
	if pk[0]["Package"] != "hello" || pk[1]["Package"] != "bash" {
		t.Fatalf("unexpected names: %v %v", pk[0]["Package"], pk[1]["Package"])
	}
	if !strings.Contains(pk[0]["Description"], "second line") {
		t.Errorf("continuation line lost: %q", pk[0]["Description"])
	}
}
