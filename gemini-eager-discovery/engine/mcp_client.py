"""Minimal pure-stdlib JSON-RPC 2.0 client for Podcast Robot MCP."""

import json
import time
import unicodedata
import urllib.error
import urllib.request

DEFAULT_ENDPOINT = "https://podcastindexrobot.com/mcp"

_ASCII_MAP = str.maketrans({
    "\u2018": "'",
    "\u2019": "'",
    "\u201a": "'",
    "\u201b": "'",
    "\u201c": '"',
    "\u201d": '"',
    "\u201e": '"',
    "\u2013": "-",
    "\u2014": "-",
    "\u2015": "-",
    "\u2212": "-",
    "\u2026": "...",
    "\u00a0": " ",
    "\u200b": "",
    "\u200c": "",
    "\u200d": "",
    "\ufeff": "",
    "\u2022": "*",
    "\u00b7": "*",
    "\u00d7": "x",
    "\u2192": "->",
    "\u2190": "<-",
})


def to_ascii(value):
    """Convert strings (and recursively dicts/lists) to clean ASCII."""
    if value is None or isinstance(value, (bool, int, float)):
        return value
    if isinstance(value, str):
        text = value.translate(_ASCII_MAP)
        text = unicodedata.normalize("NFKD", text)
        return text.encode("ascii", "ignore").decode("ascii")
    if isinstance(value, list):
        return [to_ascii(item) for item in value]
    if isinstance(value, dict):
        return {str(to_ascii(k)): to_ascii(v) for k, v in value.items()}
    return to_ascii(str(value))


class PodcastRobotMcpClient:
    """Stateless Streamable HTTP MCP client for https://podcastindexrobot.com/mcp."""

    def __init__(self, endpoint=DEFAULT_ENDPOINT, timeout=25, delay_sec=0.25):
        self.endpoint = endpoint
        self.timeout = timeout
        self.delay_sec = delay_sec
        self._next_id = 1
        self.session_log = []

    def _rpc(self, method, params=None, log_meta=None):
        req_id = self._next_id
        self._next_id += 1
        payload = {"jsonrpc": "2.0", "id": req_id, "method": method}
        if params is not None:
            payload["params"] = params

        body = json.dumps(payload).encode("utf-8")
        req = urllib.request.Request(
            self.endpoint,
            data=body,
            method="POST",
            headers={
                "Content-Type": "application/json",
                "Accept": "application/json, text/event-stream",
                "User-Agent": "EagerDiscovery/1.0",
            },
        )

        if self.delay_sec > 0 and req_id > 1:
            time.sleep(self.delay_sec)

        started = time.time()
        entry = {
            "id": req_id,
            "method": method,
            "params": to_ascii(log_meta if log_meta is not None else params),
            "endpoint": self.endpoint,
        }

        last_err = None
        for attempt in range(2):
            try:
                with urllib.request.urlopen(req, timeout=self.timeout) as resp:
                    raw = resp.read().decode("utf-8", errors="replace")
                    data = json.loads(raw)
                    entry["httpStatus"] = resp.status
                    entry["durationMs"] = int((time.time() - started) * 1000)
                    if "error" in data:
                        entry["ok"] = False
                        entry["error"] = to_ascii(data["error"])
                        self.session_log.append(entry)
                        raise RuntimeError(f"MCP error in {method}: {entry['error']}")
                    entry["ok"] = True
                    result = data.get("result", {})
                    if isinstance(result, dict):
                        if "structuredContent" in result:
                            sc = result["structuredContent"]
                            entry["summary"] = _summarize_structured(sc)
                        elif "tools" in result:
                            entry["summary"] = {"toolCount": len(result["tools"])}
                        elif "serverInfo" in result:
                            entry["summary"] = to_ascii({
                                "serverInfo": result.get("serverInfo"),
                                "protocolVersion": result.get("protocolVersion"),
                            })
                    self.session_log.append(entry)
                    return result
            except urllib.error.HTTPError as exc:
                last_err = exc
                if exc.code in (429, 502, 503, 504) and attempt == 0:
                    retry_after = exc.headers.get("Retry-After", "3")
                    try:
                        wait_s = min(max(float(retry_after), 1.0), 10.0)
                    except ValueError:
                        wait_s = 3.0
                    time.sleep(wait_s)
                    continue
                entry["httpStatus"] = exc.code
                entry["ok"] = False
                entry["error"] = to_ascii(str(exc))
                entry["durationMs"] = int((time.time() - started) * 1000)
                self.session_log.append(entry)
                raise
            except Exception as exc:
                last_err = exc
                if attempt == 0:
                    time.sleep(1.5)
                    continue
                entry["ok"] = False
                entry["error"] = to_ascii(str(exc))
                entry["durationMs"] = int((time.time() - started) * 1000)
                self.session_log.append(entry)
                raise
        raise RuntimeError(f"Failed MCP call {method}: {last_err}")

    def initialize(self, client_name="eager-discovery-seeder", client_version="1.0.0"):
        return self._rpc(
            "initialize",
            {
                "protocolVersion": "2025-03-26",
                "capabilities": {},
                "clientInfo": {"name": client_name, "version": client_version},
            },
        )

    def list_tools(self):
        return self._rpc("tools/list")

    def call_tool(self, name, arguments=None):
        args = arguments or {}
        result = self._rpc(
            "tools/call",
            {"name": name, "arguments": args},
            log_meta={"name": name, "arguments": args},
        )
        if result.get("isError"):
            sc = result.get("structuredContent") or {}
            raise RuntimeError(f"MCP tool {name} returned error: {to_ascii(sc)}")
        if "structuredContent" in result:
            return result["structuredContent"]
        content = result.get("content") or []
        if content and content[0].get("type") == "text":
            return json.loads(content[0]["text"])
        return result


def _summarize_structured(sc):
    if not isinstance(sc, dict):
        return {}
    summary = {}
    for key in ("count", "feedId", "title", "popularity", "itemCount"):
        if key in sc:
            summary[key] = to_ascii(sc[key])
    for key in ("feeds", "episodes", "recommendedBy", "recommends", "funding", "podroll"):
        if isinstance(sc.get(key), list):
            summary[f"{key}Count"] = len(sc[key])
    return summary
