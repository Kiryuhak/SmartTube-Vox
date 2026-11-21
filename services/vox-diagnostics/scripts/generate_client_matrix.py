import json
import os

ev_dir = r'c:\Dev\SmartTube-VOX-Private\private-qa\evidence\vox12-r14'

client_matrix = {
  "milestone": "VOX12-R14",
  "generated_at": "2026-11-21T10:16:00Z",
  "mcp_version_transports": {
    "2026-07-28": {
      "transport": "Streamable HTTP (Stateless)",
      "endpoint": "/mcp",
      "handshake_required": False,
      "session_header": "OMITTED_STATELESS",
      "header_validation": "Mcp-Method and Mcp-Name matched against RPC",
      "official_sdk_support": "PASS",
      "local_verification": "PASS"
    },
    "2025-11-25": {
      "transport": "Streamable HTTP (Stateful)",
      "endpoint": "/mcp",
      "handshake_required": True,
      "session_header": "Mcp-Session-Id",
      "official_sdk_support": "PASS",
      "local_verification": "PASS"
    },
    "2025-03-26": {
      "transport": "Streamable HTTP (Stateful)",
      "endpoint": "/mcp",
      "handshake_required": True,
      "session_header": "Mcp-Session-Id",
      "official_sdk_support": "PASS",
      "local_verification": "PASS"
    },
    "2024-11-05": {
      "transport": "Legacy SSE",
      "endpoint": "/sse",
      "messages_endpoint": "/messages",
      "streamable_http_rejection": "HTTP 400 with UNSUPPORTED_PROTOCOL_TRANSPORT redirect to /sse",
      "official_sdk_support": "PASS",
      "local_verification": "PASS"
    }
  },
  "client_matrix": [
    {
      "client": "Official @modelcontextprotocol/sdk v1.32.2",
      "transport": "StreamableHTTPClientTransport",
      "tested_versions": ["2026-07-28", "2025-11-25", "2025-03-26"],
      "auth_mechanism": "Bearer token via PKCE authorization_code",
      "status": "LOCAL_VERIFIED_PASS",
      "details": "Client connect(), listTools(), callTool() verified on host mock server"
    },
    {
      "client": "ChatGPT Custom MCP Web Connector (Discovery Scanner)",
      "transport": "Streamable HTTP or SSE (pending scan)",
      "endpoints_used": [
        "GET /.well-known/oauth-authorization-server",
        "GET /.well-known/oauth-protected-resource",
        "POST /oauth/authorize",
        "POST /oauth/token",
        "POST /mcp"
      ],
      "status": "PENDING_LIVE_CONNECTION",
      "blocking_gates": ["OWNER_GATE_B_STAGING_DEPLOY", "OWNER_GATE_C_CHATGPT_REGISTRATION"],
      "details": "Discovery and token flow fully implemented on host; requires live HTTPS staging deploy for ChatGPT Web scanner verification"
    },
    {
      "client": "Legacy SSE Client (Python / curl / EventSource)",
      "transport": "SSE GET /sse + POST /messages?sessionId=...",
      "tested_versions": ["2024-11-05"],
      "auth_mechanism": "Bearer token query or header",
      "status": "LOCAL_VERIFIED_PASS",
      "details": "Honest separation verified: /mcp rejects with 400, /sse connects and emits endpoint event"
    }
  ],
  "staging_deployment_status": {
    "cloudflare_worker": "NOT_DEPLOYED_AWAITING_OWNER_GATE_B",
    "chatgpt_integration": "NOT_CONNECTED_AWAITING_OWNER_GATE_C",
    "production_d1_writes": "NOT_AUTHORIZED_AWAITING_OWNER_GATE_D"
  }
}

with open(os.path.join(ev_dir, 'mcp_client_compatibility_matrix.json'), 'w', encoding='utf-8') as f:
    json.dump(client_matrix, f, indent=2)

print('Wrote mcp_client_compatibility_matrix.json')
