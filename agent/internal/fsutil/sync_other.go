package fsutil

import (
	"errors"
	"syscall"
)

// isUnsupportedSync reports errors from fsync on directories that some filesystems do not support.
func isUnsupportedSync(err error) bool {
	return errors.Is(err, syscall.EINVAL) || errors.Is(err, syscall.ENOTSUP)
}
