#!/usr/bin/env python3
"""A mail relay for the end-to-end tests: it takes every mail, sends none on, and shows them over HTTP.

  GET /messages?to=<address>   [{"to": [...], "subject": "...", "body": "..."}], oldest first
  GET /health

Standard library only, so it runs in a bare python:3-alpine container. NEVER for a real deployment.
"""
import email
import email.policy
import json
import socketserver
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

MESSAGES = []


class Smtp(socketserver.StreamRequestHandler):
    """As much of SMTP as a mail client needs to hand over a mail."""

    def say(self, line):
        self.wfile.write(line.encode() + b"\r\n")

    def handle(self):
        to = []
        self.say("220 mail-stub")
        for raw in iter(self.rfile.readline, b""):
            command = raw.decode(errors="replace").strip()
            verb = command[:4].upper()
            if verb == "QUIT":
                self.say("221 bye")
                return
            if verb == "RCPT":
                to.append(command.split(":", 1)[1].split("<", 1)[-1].split(">", 1)[0].strip().lower())
            elif verb in ("RSET", "MAIL"):
                to = []
            elif verb == "DATA":
                self.say("354 go on")
                lines = []
                for line in iter(self.rfile.readline, b""):
                    if line.rstrip(b"\r\n") == b".":
                        break
                    lines.append(line[1:] if line.startswith(b"..") else line)
                mail = email.message_from_bytes(b"".join(lines), policy=email.policy.default)
                part = mail.get_body(("html", "plain"))
                MESSAGES.append({"to": to, "subject": str(mail["subject"]), "body": part.get_content() if part else ""})
            self.say("250 ok")


class Web(BaseHTTPRequestHandler):
    def do_GET(self):
        address = urlsplit(self.path)
        if address.path == "/health":
            found = {"status": "up"}
        elif address.path == "/messages":
            to = parse_qs(address.query).get("to", [""])[0].lower()
            found = [m for m in MESSAGES if not to or to in m["to"]]
        else:
            self.send_error(404)
            return
        body = json.dumps(found).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args):
        """A reset link is in the mails: nothing is logged."""


class Server(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True


if __name__ == "__main__":
    threading.Thread(target=Server(("", 1025), Smtp).serve_forever, daemon=True).start()
    ThreadingHTTPServer(("", 8025), Web).serve_forever()
