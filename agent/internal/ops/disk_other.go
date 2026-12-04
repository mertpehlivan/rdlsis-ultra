//go:build !linux

package ops

import "errors"

// DiskUsage of the filesystem holding a path.
type DiskUsage struct {
	Path        string  `json:"path"`
	TotalBytes  uint64  `json:"totalBytes"`
	FreeBytes   uint64  `json:"freeBytes"`
	UsedPercent float64 `json:"usedPercent"`
}

func diskUsage(string) (*DiskUsage, error) {
	return nil, errors.New("disk usage is only available on Linux")
}
