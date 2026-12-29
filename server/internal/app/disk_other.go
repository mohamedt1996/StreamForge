//go:build !linux && !darwin

package app

// diskFree isn't known here; the configured limit still applies.
func diskFree(string) int64 { return 1 << 62 }
