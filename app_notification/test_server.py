"""Tiny WebSocket test server: every line you type is sent to all connected phones.

    pip install websockets
    python test_server.py            # listens on 0.0.0.0:8080
    python test_server.py 8765       # use another port if 8080 is taken

Type plain text, or JSON like {"title": "Alert", "body": "Door opened"}.
"""
import asyncio
import sys

import websockets

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 8080

clients = set()


async def handler(ws):
    clients.add(ws)
    print(f"phone connected ({len(clients)} total)")
    try:
        await ws.wait_closed()
    finally:
        clients.discard(ws)
        print(f"phone disconnected ({len(clients)} total)")


async def main():
    async with websockets.serve(handler, "0.0.0.0", PORT):
        print(f"listening on ws://0.0.0.0:{PORT} - type a message and press Enter")
        loop = asyncio.get_running_loop()
        while True:
            line = await loop.run_in_executor(None, input)
            if line.strip():
                websockets.broadcast(clients, line)


asyncio.run(main())
