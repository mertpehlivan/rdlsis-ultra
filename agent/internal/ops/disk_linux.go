package ops

import (
	"math"
	"syscall"
)

// DiskUsage of the filesystem holding a path.
type DiskUsage struct {
	Path        string  `json:"path"`
	TotalBytes  uint64  `json:"totalBytes"`
	FreeBytes   uint64  `json:"freeBytes"`
	UsedPercent float64 `json:"usedPercent"`
}

func diskUsage(path string) (*DiskUsage, error) {
	var st syscall.Statfs_t
	if err := syscall.Statfs(path, &st); err != nil {
		return nil, err
	}
	total := st.Blocks * uint64(st.Bsize)
	free := st.Bavail * uint64(st.Bsize)
	used := 0.0
	if total > 0 {
		used = math.Round(float64(total-st.Bfree*uint64(st.Bsize))/float64(total)*1000) / 10
	}
	return &DiskUsage{Path: path, TotalBytes: total, FreeBytes: free, UsedPercent: used}, nil
}
