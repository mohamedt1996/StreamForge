//go:build linux || darwin

package app

import "syscall"

// diskFree returns the bytes this server may still write to the disk that holds path.
func diskFree(path string) int64 {
	var s syscall.Statfs_t
	if err := syscall.Statfs(path, &s); err != nil {
		return 1 << 62
	}
	return int64(s.Bavail) * int64(s.Bsize)
}
