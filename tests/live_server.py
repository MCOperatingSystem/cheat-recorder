#!/usr/bin/env python3
"""Plays an honest and a cheating player on a real dedicated server with the built jar and Fabric API,
and looks at what was recorded.

Usage: PROTOCOL=779 live_server.py SERVER_DIR PACKETS_JSON PORT
PROTOCOL is the protocol_version in the server jar's version.json.

SERVER_DIR holds server.jar (Fabric's server launcher) and mods/. PACKETS_JSON is the packet list
of that Minecraft version: java -DbundlerMainClass=net.minecraft.data.Main -jar server.jar --reports
The world and recordings in SERVER_DIR are deleted first.
"""
import hashlib
import json
import os
import re
import shutil
import socket
import struct
import subprocess
import sys
import threading
import time
import uuid
import zipfile
import zlib
from pathlib import Path

directory, packets, port = Path(sys.argv[1]), json.loads(Path(sys.argv[2]).read_text()), int(sys.argv[3])
ECHOES_POSITION = 777  # Minecraft 26.3: the client answers a teleport with where it ended up


def varint(n):
    n &= 0xFFFFFFFF
    out = b""
    while n > 127:
        out += bytes([n & 127 | 128])
        n >>= 7
    return out + bytes([n])


def read_varint(data, i):
    n = shift = 0
    while True:
        b = data[i]
        i += 1
        n |= (b & 127) << shift
        if b < 128:
            return n, i
        shift += 7


def string(s):
    return varint(len(s.encode())) + s.encode()


class Client:
    """Just enough of a Minecraft client to join, stay connected and vanish."""

    def __init__(self, name, stop_at=None):
        self.name, self.stop_at = name, stop_at
        self.state, self.compressed, self.compress_later, self.refused = "login", False, False, None
        self.position = [0.0] * 5
        self.joined = threading.Event()
        self.sock = socket.create_connection(("127.0.0.1", port))
        self.send("handshake", "intention", varint(server.protocol) + string("localhost") + struct.pack(">H", port) + varint(2))
        offline = bytearray(hashlib.md5(f"OfflinePlayer:{name}".encode()).digest())
        offline[6], offline[8] = offline[6] & 15 | 48, offline[8] & 63 | 128
        self.send("login", "hello", string(name) + uuid.UUID(bytes=bytes(offline)).bytes)
        threading.Thread(target=self.run, daemon=True).start()

    def send(self, state, name, body=b""):
        data = varint(packets[state]["serverbound"]["minecraft:" + name]["protocol_id"]) + body
        if self.compressed:
            data = varint(0) + data
        self.sock.sendall(varint(len(data)) + data)

    def exactly(self, n):
        data = b""
        while len(data) < n:
            part = self.sock.recv(n - len(data))
            if not part:
                raise ConnectionError
            data += part
        return data

    def run(self):
        try:
            while True:
                head = b""
                while not head or head[-1] > 127:
                    head += self.exactly(1)
                data = self.exactly(read_varint(head, 0)[0])
                if self.compressed:
                    size, i = read_varint(data, 0)
                    data = zlib.decompress(data[i:]) if size else data[i:]
                number, i = read_varint(data, 0)
                names = packets[self.state]["clientbound"]
                self.handle(next(n for n, p in names.items() if p["protocol_id"] == number)[10:], data[i:])
        except OSError:
            pass

    def handle(self, name, body):
        if name == "login_compression":
            self.compressed = True
        elif name == "setup_compression":  # 26.4: starts once the login is acknowledged
            self.compress_later = True
        elif name in ("login_disconnect", "disconnect"):
            self.refused = body
        elif name == "login_finished":
            self.send("login", "login_acknowledged")
            self.compressed = self.compressed or self.compress_later
            self.state = "configuration"
        elif name == self.stop_at:
            self.quit()
        elif name == "select_known_packs":
            self.send("configuration", "select_known_packs", body)
        elif name == "finish_configuration":
            self.send("configuration", "finish_configuration")
            self.state = "play"
        elif name == "keep_alive":
            self.send(self.state, "keep_alive", body)
        elif name == "ping":
            self.send(self.state, "pong", body)
        elif name == "login":
            self.id = struct.unpack_from(">i", body)[0]
        elif name == "chunk_batch_finished":
            self.send("play", "chunk_batch_received", struct.pack(">f", 20))
        elif name == "player_position":
            self.accept_teleport(body)
            if not self.joined.is_set():
                self.send("play", "player_loaded")
                self.joined.set()

    def accept_teleport(self, body):
        number, i = read_varint(body, 0)
        x, y, z, _, _, _, yaw, pitch, relative = struct.unpack_from(">6d2fI", body, i)
        target = [x, y, z, yaw, pitch]
        self.position = [v + old if relative >> bit & 1 else v for bit, (v, old) in enumerate(zip(target, self.position))]
        answer = varint(number)
        if server.protocol >= ECHOES_POSITION:
            answer += struct.pack(">3d2f", *self.position)
        self.send("play", "accept_teleportation", answer)

    def move(self, x, y, z, yaw=0.0, ground=True, ticks=1):
        for _ in range(ticks):
            self.position = [x, y, z, yaw, 0.0]
            self.send("play", "move_player_pos_rot", struct.pack(">3d2fB", x, y, z, yaw, 0, ground))
            self.send("play", "client_tick_end")
            time.sleep(0.05)

    def walk(self, x, z, yaw=0.0):
        """In a straight line at a normal walking speed."""
        x0, y, z0 = self.position[:3]
        steps = max(1, round(((x - x0) ** 2 + (z - z0) ** 2) ** 0.5 / 0.2))
        for n in range(1, steps + 1):
            self.move(x0 + (x - x0) * n / steps, y, z0 + (z - z0) * n / steps, yaw)

    def hit(self, other):
        if "minecraft:attack" in packets["play"]["serverbound"]:
            self.send("play", "attack", varint(other.id))
        else:
            self.send("play", "interact", varint(other.id) + varint(1) + b"\0")

    def mine(self, x, y, z):
        block = (x & 0x3FFFFFF) << 38 | (z & 0x3FFFFFF) << 12 | y & 0xFFF
        self.send("play", "player_action", varint(0) + struct.pack(">Q", block) + b"\1" + varint(1))
        time.sleep(0.2)

    def quit(self):
        self.sock.close() if self.state != "play" else self.sock.shutdown(socket.SHUT_RDWR)


class Server:
    def start(self):
        self.lines = []
        java = os.environ.get("JAVA", "java")
        self.process = subprocess.Popen([java, "-Xmx1500M", "-jar", "server.jar", "nogui"], cwd=directory, text=True,
                                        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        threading.Thread(target=self.read, daemon=True).start()
        self.wait(r"Done \(", 0, 240)

    def read(self):
        for line in self.process.stdout:
            self.lines.append(line.rstrip())

    def wait(self, pattern, start, seconds=15):
        end = time.time() + seconds
        while time.time() < end:
            for line in self.lines[start:]:
                if re.search(pattern, line):
                    return line
            if self.process.poll() is not None:
                break
            time.sleep(0.05)
        print("\n".join(self.lines[-40:]))
        raise AssertionError(f"no line matching {pattern!r}")

    def run(self, command, answer=None):
        start = len(self.lines)
        self.process.stdin.write(command + "\n")
        self.process.stdin.flush()
        if answer:
            return self.wait(answer, start)

    def mark(self):
        return len(self.lines)

    def settle(self):
        """Waits until everything sent so far is done: the console answers commands in order."""
        time.sleep(0.5)
        self.run("list", "players online")

    def online(self):
        return set(re.search(r"online: ?(.*)", self.run("list", "players online"))[1].replace(" ", "").split(",")) - {""}

    def since(self, start):
        return "\n".join(self.lines[start:])

    def stop(self):
        self.run("stop")
        self.process.wait(60)

    def crash(self):
        self.process.kill()
        self.process.wait()


def check(what, ok):
    print(("ok    " if ok else "FAIL  ") + what, flush=True)
    if not ok:
        print("\n".join(server.lines[-30:]))
        server.crash()
        sys.exit(1)


def join(name):
    client = Client(name)
    if not client.joined.wait(10) and client.state == "login":
        # the first connection to a new server sometimes gets no answer at all, also without this mod
        client.quit()
        client = Client(name)
    check(f"{name} joins", client.joined.wait(30))
    server.settle()
    return client


def leave(client):
    start = server.mark()
    client.quit()
    server.wait(f"{client.name} lost connection", start)
    server.settle()
    return server.since(start)


def teleport(client, x, y, z):
    server.run(f"tp {client.name} {x} {y} {z}", "Teleported")
    time.sleep(0.5)


def moments(name):
    file = recordings / name / "moments.txt"
    return [line[21:].split("  (at")[0] for line in file.read_text().splitlines()] if file.exists() else []


def marked(name):
    """The marks in all finished recordings of a player."""
    found = []
    for file in sorted((recordings / name).glob("*.zip")):
        with zipfile.ZipFile(file) as z:
            check(f"{name}'s {file.name} isn't damaged", z.testzip() is None)
            meta = json.loads(z.read("metadata.json"))
            check(f"  it's {meta['total_ticks'] / 20:.0f} s long", meta["total_ticks"] > 20)
            for _, mark in sorted(meta["markers"].items(), key=lambda m: int(m[0])):
                found += re.sub(r" \([^)]*\)", "", mark["description"]).split(", ")
    return found


def saved(name, count):
    end = time.time() + 30
    while time.time() < end and len(list((recordings / name).glob("*.zip"))) < count:
        time.sleep(0.2)
    time.sleep(1)
    return len(list((recordings / name).glob("*.zip")))



recordings = directory / "recordings" / "players"
for old in ("world", "logs", "recordings", "config"):
    shutil.rmtree(directory / old, ignore_errors=True)
(directory / "eula.txt").write_text("eula=true\n")
(directory / "server.properties").write_text(
    f"online-mode=false\nserver-port={port}\nserver-ip=127.0.0.1\nlevel-type=minecraft\\:flat\n"
    "spawn-protection=0\nview-distance=5\nsimulation-distance=4\ndifficulty=peaceful\nwhite-list=false\n")
(directory / "config").mkdir()
(directory / "config" / "cheat-recorder.json").write_text('{"minutesPerRecording": 1}')
for name, days in (("old.zip", 8), ("newer.zip", 6)):
    file = recordings / "Zoe" / name
    file.parent.mkdir(parents=True, exist_ok=True)
    file.write_bytes(b"x")
    os.utime(file, (time.time() - days * 86400,) * 2)
(recordings / "Zoe" / "crashed" / "level_chunk_caches").mkdir(parents=True)

server = Server()
server.protocol = int(os.environ["PROTOCOL"])
server.start()
try:
    check("a week-old recording and an empty one from before a crash are deleted, a newer one isn't", [f.name for f in (recordings / "Zoe").iterdir()] == ["newer.zip"])
    server.run("setworldspawn 0 -60 0")
    began = time.time()
    ann, bob = join("Ann"), join("Bob")
    for player in (ann, bob):
        server.run(f"gamemode survival {player.name}")
        server.run(f"give {player.name} diamond_pickaxe", "Gave")
        server.run(f"attribute {player.name} block_break_speed base set 1024")
        server.run(f"attribute {player.name} max_health base set 200")

    # Ann plays fair
    teleport(ann, 2.5, -60, 2.5)
    teleport(bob, 2.5, -60, 5)
    server.run("fill 8 -60 2 12 -60 2 stone")
    server.run("setblock 10 -60 2 diamond_ore")
    server.run("setblock 11 -60 2 deepslate_diamond_ore")
    ann.move(2.5, -60, 2.5, ticks=25)
    ann.hit(bob)
    ann.walk(9.5, 4.5, -90)
    ann.mine(10, -60, 2)
    ann.mine(11, -60, 2)
    server.settle()
    check("fair play gives no suspicious marks, and one per vein: " + str(moments("Ann")), moments("Ann") == ["Attacked Bob", "Mined diamond ore"])

    # Bob doesn't
    teleport(ann, 2.5, -60, 2.5)
    teleport(bob, 2.5, -60, 7.3)
    time.sleep(1.2)
    bob.hit(ann)
    server.settle()
    check("a hit from 4.5 blocks: " + str(moments("Bob")), moments("Bob") == ["Attacked Ann", "Hit Ann from too far away (4.5 blocks)"])
    bob.move(2.5, -60, 60.5)
    server.settle()
    check("a jump of 50 blocks", moments("Bob")[-1] == "Moved too fast")
    server.run("fill -2 -60 20 6 -57 20 stone")
    teleport(bob, 2.5, -60, 18.5)
    bob.move(2.5, -60, 18.5)
    bob.move(2.5, -60, 22.5)
    server.settle()
    check("walking through a wall", moments("Bob")[-1] == "Moved through blocks")
    teleport(bob, 2.5, -50, 10.5)
    bob.move(2.5, -50, 10.5, ground=False, ticks=45)
    server.settle()
    check("hanging in the air", moments("Bob")[-1] == "Floating in the air")
    teleport(bob, 2.5, -60, 5)
    server.run("damage Bob 1000 player_attack by Ann", "Applied")
    server.settle()
    check("kills, on both sides", moments("Ann")[-1] == "Killed Bob" and moments("Bob")[-1] == "Killed by Ann")

    while time.time() - began < 68:
        ann.walk(8.5, 8.5)
        ann.walk(2.5, 2.5)
    check("a new recording starts after the set time", saved("Ann", 1) == 1)
    ann.walk(8.5, 8.5)
    leave(ann)
    check("leaving saves the rest", saved("Ann", 2) == 2)
    server.stop()
    check("so does stopping the server", saved("Bob", 2) == 2)
    for name in ("Ann", "Bob"):
        found, expected = marked(name), [re.sub(r" \(.*", "", m) for m in moments(name)]
        check(f"all marks are in {name}'s recordings: {found}", found == expected)

    server.start()
    ann = join("Ann")
    ann.walk(ann.position[0] + 10, ann.position[2])
    # what was recorded is written to disk every five minutes and when changing dimensions
    server.run("execute in the_nether run tp Ann 0 200 0", "Teleported")
    end = time.time() + 20
    while time.time() < end and not list((recordings / "Ann").glob("*/metadata.json")):
        time.sleep(0.2)
    time.sleep(0.5)
    server.crash()
    server.start()
    check("what was recorded before a crash is saved", saved("Ann", 3) == 3)
    marked("Ann")
    started = next(i for i, line in enumerate(server.lines) if "Done (" in line)
    errors = [line for line in server.lines[started:] if "/ERROR]" in line or "Exception" in line]
    check("no errors in the log " + "".join(errors), not errors)
    server.stop()
    print("PASS")
finally:
    if server.process.poll() is None:
        server.crash()
