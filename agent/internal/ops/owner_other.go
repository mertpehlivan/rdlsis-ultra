//go:build !linux

package ops

import "os"

// fileOwner is only known on Linux.
func fileOwner(os.FileInfo) (int, bool) { return 0, false }
