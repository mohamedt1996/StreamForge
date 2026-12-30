#!/bin/bash
# Leaves out of TorrServer what the Android apps never use: its web pages (splash pictures, source
# maps), API documentation pages, Telegram bot and AI assistant interface. They were two thirds of the
# engine, and the documentation pages were also unpacked into memory at every start.
# Usage: trim-torrserver.sh <TorrServer>/server
set -euo pipefail
cd "$1"

# The files stay, because the Go code embeds them by name; only their contents go.
pages=web/pages/template/pages
test -f "${pages}/index.html"
find "${pages}" -type f -exec truncate -s 0 {} +
echo '<!doctype html><title>StreamForge</title>StreamForge torrent engine' > "${pages}/index.html"

grep -q 'func swaggerHandler() gin.HandlerFunc' web/swagger.go
cat > web/swagger.go <<'GO'
package web

import (
	"net/http"

	"github.com/gin-gonic/gin"
)

func swaggerHandler() gin.HandlerFunc {
	return func(c *gin.Context) { c.Status(http.StatusNotFound) }
}
GO

rm -rf tgbot mcp
mkdir tgbot mcp
cat > tgbot/tgbot.go <<'GO'
package tgbot

func Start(token string) error { return nil }
GO
cat > mcp/mcp.go <<'GO'
package mcp

import "github.com/gin-gonic/gin"

func Mount(route gin.IRouter) {}
GO
