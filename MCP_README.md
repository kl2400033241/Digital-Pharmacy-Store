# Zing Zing Pharmacy MCP server

The Spring Boot backend includes a [Model Context Protocol](https://modelcontextprotocol.io) server, so MCP clients such as Claude Desktop and Cursor can search the catalog, price an order, track deliveries and read the admin analytics and LLM telemetry. It runs inside the backend process; there is nothing extra to install or start.

| | |
| --- | --- |
| Endpoint | `POST http://localhost:8080/mcp` |
| Transport | Streamable HTTP, single JSON response per request (`GET` returns 405; no server-initiated streams) |
| Protocol | JSON-RPC 2.0; MCP versions `2025-06-18` (latest), `2025-03-26`, `2024-11-05` |
| Methods | `initialize`, `notifications/initialized` (202), `ping`, `tools/list`, `tools/call` |
| Data access | Read-only. No tool places orders, changes stock or returns customer names, phone numbers, addresses or e-mails. |

## Tools

| Tool | Arguments | Returns |
| --- | --- | --- |
| `search_medicines` | `query` (required), `category`, `in_stock_only`, `limit` | Matching medicines with price, live stock, stock status and Rx flag |
| `preview_order` | `items`: `[{ "name": "paracetamol 650", "quantity": 2 }]` | Matched lines, unresolved names, subtotal, delivery fee, total. Nothing is ordered. |
| `track_order` | `tracking_number` (e.g. `ZZP20261216ABC123`) | Status, milestones with time and location, estimated delivery, items |
| `get_inventory_summary` | none | Valuation by category, in / low / out-of-stock counts, restock suggestions |
| `get_sales_analytics` | none | Orders and revenue by status and payment, top sellers, fulfilment times |
| `reconcile_stock` | none | Consistency checks across orders, totals, history and stock; units committed to open orders |
| `get_llm_telemetry_and_alerts` | `recent_calls`, `model`, `status` | Per-model success / fallback / error rates, latency, unresolved rate, feedback, best and weakest task, mistakes, active alerts, thresholds |

Each `tools/call` result has a short `content[0].text` summary and the full data in `structuredContent`. Tool failures (for example an unknown tracking number) come back as a normal result with `isError: true`; protocol errors use JSON-RPC codes (`-32700` parse error, `-32600` invalid request, `-32601` unknown method, `-32602` unknown tool or bad params, `-32001` unauthorized).

## Access control

| Setting | Behaviour |
| --- | --- |
| `MCP_SERVER_TOKEN` set | Every client must send `Authorization: Bearer <token>`, from any address. Wrong or missing token: HTTP 401 with `WWW-Authenticate: Bearer`. |
| No token, `MCP_ALLOW_LOCAL=true` (default) | Only loopback clients (`127.0.0.1`, `::1`) are served; others get 403. Convenient for local development. |
| No token, `MCP_ALLOW_LOCAL=false` | Every request is refused (403). Use this in production until a token is configured. |
| `MCP_ENABLED=false` | The endpoint answers 404. |

Browser requests that carry an `Origin` header are only accepted from `CORS_ALLOWED_ORIGINS`, which blocks DNS-rebinding attacks from other websites. The token is compared in constant time and never logged (the log scrubber masks `Authorization` headers).

Generate a token and keep it in your environment, never in a file you commit:

```powershell
# PowerShell (current session only)
$bytes = New-Object byte[] 32; [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
$env:MCP_SERVER_TOKEN = [Convert]::ToBase64String($bytes)
```

```bash
export MCP_SERVER_TOKEN="$(openssl rand -base64 32)"
```

Start the backend from the same shell so it reads the same variable.

## Client setup

[`mcp-config.json`](mcp-config.json) has ready-to-copy snippets.

**Cursor** (`.cursor/mcp.json` or `~/.cursor/mcp.json`) connects over HTTP directly:

```json
{
  "mcpServers": {
    "zing-zing-pharmacy": {
      "url": "http://localhost:8080/mcp",
      "headers": { "Authorization": "Bearer ${env:MCP_SERVER_TOKEN}" }
    }
  }
}
```

**Claude Desktop** (`claude_desktop_config.json`) uses the `mcp-remote` bridge (needs Node.js 18+):

```json
{
  "mcpServers": {
    "zing-zing-pharmacy": {
      "command": "npx",
      "args": ["-y", "mcp-remote", "http://localhost:8080/mcp", "--header", "Authorization: Bearer ${MCP_SERVER_TOKEN}"],
      "env": { "MCP_SERVER_TOKEN": "${MCP_SERVER_TOKEN}" }
    }
  }
}
```

Restart the client after editing its config. On a local machine without `MCP_SERVER_TOKEN` you can drop the header lines.

## Try it with curl

```bash
TOKEN="$MCP_SERVER_TOKEN"
curl -s http://localhost:8080/mcp -H "Content-Type: application/json" -H "Authorization: Bearer $TOKEN" \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"curl","version":"1"}}}'
curl -s http://localhost:8080/mcp -H "Content-Type: application/json" -H "Authorization: Bearer $TOKEN" \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'
curl -s http://localhost:8080/mcp -H "Content-Type: application/json" -H "Authorization: Bearer $TOKEN" \
  -d '{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"search_medicines","arguments":{"query":"paracetamol","in_stock_only":true}}}'
```

## Optional: PostgreSQL MCP server for AI debugging

This is separate from the app. Nothing MCP-related goes into `pom.xml` (the `/mcp` server above is plain Spring MVC), and the repo/code MCP usage above needs no extra password. To let an AI client query the database directly, run the reference PostgreSQL MCP server through `npx`. It runs every query in a read-only transaction. Prefer a read-only login where you have one, otherwise reuse the same `DB_USERNAME` / `DB_PASSWORD` as the backend:

```json
{
  "mcpServers": {
    "pharmacy-db": {
      "command": "npx",
      "args": ["-y", "@modelcontextprotocol/server-postgres",
               "postgresql://<DB_USERNAME>:<URL-encoded DB_PASSWORD>@localhost:5432/digital_pharmacy"]
    }
  }
}
```

Keep the filled-in copy outside Git: `*.local.json` is gitignored (for example `mcp-postgres.local.json` at the repo root). Claude Code users can run `claude mcp add pharmacy-db --scope local -- npx -y @modelcontextprotocol/server-postgres "<connection URL>"` instead, which stores it in the user config, not the repo.

## Tests

`McpServerIntegrationTest` covers `initialize` (version negotiation and session header), `tools/list`, every tool through `tools/call`, tool and protocol errors, and token checks. `McpAccessPolicyTest` covers loopback-only mode, the production setting, disabled mode and `Origin` checks.
