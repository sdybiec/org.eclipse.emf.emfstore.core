#!/usr/bin/env python3
# Copyright (c) 2026 Contributors to this EMFStore fork.
# All rights reserved. This program and the accompanying materials
# are made available under the terms of the Eclipse Public License v1.0
# which accompanies this distribution, and is available at
# http://www.eclipse.org/legal/epl-v10.html
#
# Contributors: see the git history
"""Compares EMFStore 1.9.0, this fork and Vellum through Bindery's document engines.

Usage: run.py PREPARED_DIR RESULTS.json [options], after prepare.sh; report.py prints the results.

Each trial starts a new server, network proxy and clients, each in a process of
its own, warms them up on a small project, and then runs every scenario once.
All stores get the same model, edits, JVM settings, TLS certificate and server
disk. Trials of the stores alternate, so a slow phase of the machine does not
hit one store only. After each exchange the clients must hold the same content;
a trial where they don't is reported as failed. Lists in a different order are
noted in the results instead.
"""
import argparse
import json
import os
import random
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time

BUNDLE = "com.humanfactor.emf.bindery.benchmark.tests"
STORES = ("1.9.0", "fork", "vellum")
ANSWER_SECONDS = 300  # a process that takes longer to answer is stuck, and is killed
TICKS = os.sysconf("SC_CLK_TCK")


class Failed(Exception):
    pass


def environment():
    env = dict(os.environ)
    for name in ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS"):
        env.pop(name, None)
    return env


def free_port():
    with socket.socket() as s:
        s.bind(("localhost", 0))
        return s.getsockname()[1]


class Process:
    """A Java process that answers lines on standard input with lines starting with @@."""

    def __init__(self, command, log, settings=None, talks=True):
        self.log = log
        with open(log, "w") as err:
            self.p = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE if talks else err, stderr=err,
                                      text=True, env={**environment(), **(settings or {})}, cwd=os.path.dirname(log))

    def answer(self):
        limit = threading.Timer(ANSWER_SECONDS, self.p.kill)
        limit.start()
        try:
            for line in self.p.stdout:
                if line.startswith("@@ "):
                    return line[3:].strip()
        finally:
            limit.cancel()
        raise Failed("%s ended, exit code %s" % (self.log, self.p.wait()))

    def send(self, line):
        self.p.stdin.write(line + "\n")
        self.p.stdin.flush()

    def ask(self, line):
        self.send(line)
        return self.answer()

    def cpu(self):
        with open("/proc/%d/stat" % self.p.pid) as f:
            fields = f.read().rsplit(")", 1)[1].split()
        return (int(fields[11]) + int(fields[12])) / TICKS

    def live_heap(self):
        """Bytes of reachable objects."""
        out = subprocess.run(["jcmd", str(self.p.pid), "GC.class_histogram"], capture_output=True, text=True,
                             env=environment(), check=True).stdout
        return int(out.strip().splitlines()[-1].split()[2])

    def stop(self, wait=15):
        try:
            self.p.stdin.close()
            self.p.wait(wait if wait else 0.01)
        except (subprocess.TimeoutExpired, BrokenPipeError):
            self.p.kill()
            self.p.wait()
        if self.p.stdout:
            self.p.stdout.close()


class Trial:
    def __init__(self, prepared, store, args, folder):
        self.prepared, self.store, self.args, self.folder = prepared, store, args, folder
        self.measured = {}
        self.processes = []
        self.order = []
        self.server_dir = os.path.join(folder, "server")
        os.mkdir(self.server_dir)
        self.keystore = os.path.join(prepared, "server.jks" if store != "vellum" else "server.p12")
        try:
            self.server = self.start_server()
        except Failed:
            self.stop()
            raise
        self.proxy = self.start(["java", "-Xmx256m", "-cp", os.path.join(prepared, "proxy"), "ProxyMain",
                                 str(self.port), str(args.delay), str(args.bandwidth)], "proxy")
        self.proxy_port = int(self.proxy.answer())

    def start(self, command, name, settings=None, talks=True):
        process = Process(command, os.path.join(self.folder, name + ".log"), settings, talks)
        self.processes.append(process)
        return process

    def eclipse(self, name, application, properties):
        version = "1.9.0" if self.store == "1.9.0" else "fork"
        source = os.path.join(self.prepared, version, BUNDLE, "target", "work", "configuration", "config.ini")
        configuration = os.path.join(self.folder, name + "-configuration")
        os.mkdir(configuration)
        shutil.copy(source, configuration)
        with open(source) as f:
            text = f.read()
        launcher = next(entry for entry in text.replace("\\:", ":").split(",")
                        if "/org.eclipse.equinox.launcher/" in entry).split("file:")[1].split("@")[0].strip()
        return (["java", "-Xmx" + self.args.heap] + ["-D%s=%s" % p for p in properties.items()] +
                ["-cp", launcher, "org.eclipse.equinox.launcher.Main", "-nosplash", "-consoleLog",
                 "-configuration", configuration, "-data", os.path.join(self.folder, name + "-data"),
                 "-application", BUNDLE + "." + application])

    def start_server(self):
        self.port = free_port()
        settings = {}
        if self.store == "vellum":
            command = ["java", "-Xmx" + self.args.heap, "-cp", os.path.join(self.prepared, "vellum", "lib", "*"),
                       "com.humanfactor.emf.repository.launch.ServerLauncher"]
            # the server reads its settings from the environment only
            settings = {"DB_URL": "jdbc:h2:file:" + os.path.join(self.server_dir, "vellum"),
                        "REPOSITORY_PORT": self.port, "ADMIN_PORT": 0, "USERS": "admin:admin," + ",".join("u%d:u%d" % (i, i) for i in range(1, 100)), "OPERATORS": "admin",
                        "REQUEST_TIMEOUT": "300s", "DB_FORCE_WRITES": "true" if self.args.fsync else "false",
                        "REPOSITORY_TLS_KEYSTORE": self.keystore, "SECRET_REPOSITORY_TLS_PASSWORD": "benchmark",
                        "REPOSITORY_TLS_PASSWORD": "benchmark"}
        else:
            command = self.eclipse("server", "emfstoreServer", {
                "benchmark.emfstore.server": self.server_dir, "benchmark.port": self.port,
                "benchmark.keystore": self.keystore})
        server = self.start(command, "server", {"VELLUM_" + k: str(v) for k, v in settings.items()},
                            talks=False)  # it logs to standard output, which must not fill an unread pipe
        deadline = time.time() + 90
        while time.time() < deadline:
            if server.p.poll() is not None:
                raise Failed("the server ended, see " + server.log)
            try:
                socket.create_connection(("localhost", self.port), 1).close()
                return server
            except OSError:
                time.sleep(0.1)
        raise Failed("the server does not listen, see " + server.log)

    def client(self, name, workspace=None, account=""):
        client = self.start(self.eclipse(name, "client", {
            "benchmark.emfstore.server": os.path.join(self.folder, "unused")}), name)
        client.name = name
        if client.answer() != "ready":
            raise Failed(name + " did not start")
        self.do(client, "engine %s %d %s %s %s" % (
            "vellum" if self.store == "vellum" else "emfstore", self.proxy_port,
            os.path.join(self.prepared, "server.cer"), os.path.join(self.folder, workspace or name + "-workspace"), account))
        return client

    def do(self, client, command, expect=None):
        answer = json.loads(client.ask(command))
        if (answer["error"] or None) != expect:
            raise Failed("%s: '%s' answered '%s', see %s" % (client.name, command, answer["error"], client.log))
        return answer

    def traffic(self):
        """The proxy's counters, once nothing has moved for a moment."""
        last = None
        while True:
            now = json.loads(self.proxy.ask("snapshot"))
            if now == last:
                return now
            last = now
            time.sleep(0.15 + 2 * self.args.delay / 1000)

    def measure(self, scenario, client, command, expect=None):
        before = self.traffic()
        server = self.server.cpu()
        answer = self.do(client, command, expect)
        after = self.traffic()
        trips, up, down, _ = (b - a for a, b in zip(before, after))
        self.measured[scenario] = {
            "millis": answer["nanos"] / 1e6, "clientCpuMillis": answer["cpu"] / 1e6,
            "serverCpuMillis": (self.server.cpu() - server) * 1000, "allocated": answer["allocated"],
            "roundTrips": trips, "up": up, "down": down, "result": answer["result"]}
        return answer

    def same_content(self, after, *clients):
        """Fails if the clients hold different content; only notes it if a list has a different order."""
        digests = [self.do(c, "digest")["result"].split() for c in clients]
        if len({(d[0], d[4]) for d in digests}) != 1:
            raise Failed("the clients' content differs after %s: %s" % (after, digests))
        for i, what in enumerate(("books", "authors of a book", "books of an author"), 1):
            if len({d[i] for d in digests}) != 1:
                self.order.append("%s: %s" % (after, what))
        return digests[0]

    def disk(self):
        total = 0
        for folder, _, files in os.walk(self.server_dir):
            total += sum(os.path.getsize(os.path.join(folder, f)) for f in files)
        return total

    def warm_up(self, a, b, c):
        """The scenarios on small projects, so the measured ones run compiled code."""
        for i in range(self.args.warmup):
            uri = self.do(a, "create warm%d 300" % i)["result"]
            self.do(b, "open " + uri)
            for n in range(3):
                self.do(a, "edit mixed 30 %d 0 1" % (n + 1))
                self.do(a, "commit")
                self.do(b, "update")
                self.do(a, "edit titles 10 %d 0 2" % (n + 10))
                self.do(b, "edit titles 10 %d 1 2" % (n + 20))
                self.do(a, "sync")
                self.do(b, "sync")
                self.do(a, "sync")
            self.do(c, "open " + uri)
            self.same_content("warm-up", a, b, c)
            for client in (a, b, c):
                self.do(client, "close")

    def run(self):
        size, args = self.args.elements, self.args
        a, b, c = self.client("a"), self.client("b"), self.client("c")
        self.warm_up(a, b, c)
        idle = b.live_heap()
        empty = self.disk()

        uri = self.measure("share", a, "create main %d" % size)["result"]
        self.measure("checkout", b, "open " + uri)
        self.measured["checkout"]["heap"] = b.live_heap() - idle
        self.measured["share"]["disk"] = self.disk() - empty
        self.measure("edit 100", a, "edit mixed 100 1001 0 1")
        self.measure("save", a, "save")
        self.do(a, "commit")
        self.do(b, "update")
        for changes in (10, 1000):
            self.do(a, "edit mixed %d %d 0 1" % (changes, 1002 + changes))
            self.do(a, "save")
            self.measure("commit %d" % changes, a, "commit")
            self.measure("update %d" % changes, b, "update")
            content = self.same_content("update %d" % changes, a, b)
        self.measured["content"] = {"result": " ".join(content)}

        # both changed different books
        self.do(a, "edit titles 10 2001 0 2")
        self.do(b, "edit titles 10 2002 1 2")
        self.do(b, "save")
        self.do(a, "commit")
        self.measure("sync, both changed", b, "sync")
        self.do(a, "update")
        self.same_content("sync", a, b)

        # both changed the same book
        self.do(a, "edit titles 10 3001 0 1000000")
        self.do(b, "edit titles 10 3002 0 1000000")
        self.do(b, "save")
        self.do(a, "commit")
        self.measure("conflict found", b, "update", "MERGE_NEEDED")
        self.measure("conflict, keep mine", b, "keepmine")
        self.do(b, "commit")
        self.do(a, "update")
        self.same_content("conflict", a, b)

        # history: b stays behind, c has never seen the project
        before = self.disk()
        start = time.time()
        for i in range(args.history):
            self.do(a, "edit titles 10 %d 0 1" % (4000 + i))
            self.do(a, "commit")
        self.measured["history"] = {"millis": (time.time() - start) * 1000 / max(1, args.history),
                                    "disk": self.disk() - before}
        self.measure("update, %d versions" % args.history, b, "update")
        self.measure("checkout, long history", c, "open " + uri)
        self.same_content("checkout with history", a, b, c)

        # a new process opens its existing local copy
        self.do(b, "close")
        b.stop()
        b = self.client("b2", "b-workspace")
        self.measure("open after restart", b, "open " + uri)
        self.same_content("restart", a, b)
        self.measured["server"] = {"heap": self.server.live_heap()}
        return self.measured

    def contend(self):
        """Many users edit and sync at once, on a project of its own."""
        n, args = self.args.users, self.args
        clients = [self.client("u%d" % i, account="u%d" % i if i else "") for i in range(n)]
        for phase, size, rounds in (("warm", 300, 10), ("main", args.elements, args.rounds)):
            uri = self.do(clients[0], "create %s %d" % (phase, size))["result"]
            self.do(clients[0], "grant %s %d" % (uri, n - 1))
            for client in clients[1:]:
                self.do(client, "open " + uri)
            before, cpu, start = self.traffic(), self.server.cpu(), time.time()
            for i, client in enumerate(clients):
                client.send("contend %d 5 7 %d %d %d" % (rounds, i, n, args.pause if phase == "main" else 0))
            answers = [json.loads(client.answer()) for client in clients]
            seconds = time.time() - start
            cpu, after = self.server.cpu() - cpu, self.traffic()
            for client, answer in zip(clients, answers):
                if answer["error"]:
                    raise Failed("%s: %s, see %s" % (client.name, answer["error"], client.log))
            for client in clients:
                self.do(client, "sync")
            self.same_content("many users", *clients)
            for client in clients:
                self.do(client, "close")
        results = [[int(x) for x in a["result"].split()] for a in answers]
        waits = sorted(w for r in results for w in r[1:])
        self.measured["%d users" % n] = {
            "millis": waits[len(waits) // 2], "p95": waits[int(len(waits) * 0.95)], "max": waits[-1],
            "syncsPerSecond": n * args.rounds / seconds, "retries": sum(r[0] for r in results),
            "roundTrips": (after[0] - before[0]) / (n * args.rounds),
            "serverCpuMillis": cpu * 1000 / (n * args.rounds),
            "up": (after[1] - before[1]) / (n * args.rounds), "down": (after[2] - before[2]) / (n * args.rounds)}
        return self.measured

    def stop(self):
        for process in reversed(self.processes):
            process.stop(0)


def certificate(prepared):
    if os.path.exists(os.path.join(prepared, "server.cer")):
        return
    for name, kind in (("server.jks", "JKS"), ("server.p12", "PKCS12")):
        path = os.path.join(prepared, name)
        if kind == "JKS":
            command = ["-genkeypair", "-alias", "benchmark", "-keyalg", "RSA", "-keysize", "2048", "-validity", "365",
                       "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-storetype", kind,
                       "-keystore", path, "-storepass", "benchmark", "-keypass", "benchmark"]
        else:
            command = ["-importkeystore", "-srckeystore", os.path.join(prepared, "server.jks"), "-srcstorepass",
                       "benchmark", "-destkeystore", path, "-deststoretype", kind, "-deststorepass", "benchmark"]
        subprocess.run(["keytool"] + command, check=True, capture_output=True, env=environment())
    subprocess.run(["keytool", "-exportcert", "-rfc", "-alias", "benchmark", "-keystore",
                    os.path.join(prepared, "server.jks"), "-storepass", "benchmark", "-file",
                    os.path.join(prepared, "server.cer")], check=True, capture_output=True, env=environment())


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("prepared")
    parser.add_argument("results")
    parser.add_argument("--stores", default=",".join(STORES))
    parser.add_argument("--elements", type=int, default=1000)
    parser.add_argument("--trials", type=int, default=5)
    parser.add_argument("--warmup", type=int, default=10, help="small projects each client works on first")
    parser.add_argument("--history", type=int, default=100, help="versions of the history scenario")
    parser.add_argument("--delay", type=int, default=0, help="one-way network delay in ms")
    parser.add_argument("--bandwidth", type=int, default=0, help="bytes per second in each direction, 0 for no limit")
    parser.add_argument("--users", type=int, default=0, help="run the many-users scenario instead, with this many")
    parser.add_argument("--rounds", type=int, default=20, help="edits and syncs of each of the many users")
    parser.add_argument("--pause", type=int, default=1000, help="average ms between a user's syncs")
    parser.add_argument("--heap", default="2g", help="maximum heap of each client and server")
    parser.add_argument("--fsync", action="store_true", help="Vellum flushes each commit to disk; EMFStore never does")
    parser.add_argument("--work", help="where to keep the trials' files and logs (default: a new temporary folder)")
    args = parser.parse_args()
    prepared = os.path.abspath(args.prepared)
    certificate(prepared)
    work = tempfile.mkdtemp(prefix="stores-", dir=args.work)
    results = {"settings": {k: v for k, v in vars(args).items() if k not in ("prepared", "results", "work")},
               "trials": []}
    stores = args.stores.split(",")
    for number in range(args.trials):
        order = stores[:]
        random.Random(number).shuffle(order)
        for store in order:
            folder = os.path.join(work, "%s-%d" % (store, number))
            os.mkdir(folder)
            start = time.time()
            trial = None
            entry = {"store": store, "trial": number}
            try:
                trial = Trial(prepared, store, args, folder)
                entry["measured"] = trial.contend() if args.users else trial.run()
            except Failed as e:
                entry["failed"] = str(e)
                if trial:
                    entry["measured"] = trial.measured
            finally:
                if trial:
                    entry["orderDiffers"] = trial.order
                    trial.stop()
            results["trials"].append(entry)
            print("%-7s trial %d: %s, %.0f s" % (store, number, entry.get("failed", "ok"), time.time() - start),
                  flush=True)
            with open(args.results, "w") as f:
                json.dump(results, f, indent=1)
            if "failed" not in entry:
                shutil.rmtree(folder)
    print("files: " + work)
    sys.exit(any("failed" in t for t in results["trials"]))


if __name__ == "__main__":
    main()
