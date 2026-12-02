#!/usr/bin/env python3
"""Pinned integration candidate, no blanket conflict resolution or network."""
import re
import subprocess
from pathlib import Path

NATIVE = "f49952cc778c7fb17af68a8e9f759754f66fdd20"
AUX = "a129903b2f390f0105a6aca19184ab92c99895e3"
ROOT = "app/src/main/java/com/music/aria/"
SESSION = ROOT + "acquisition/a0/SoulseekActiveSession.kt"
DAO = ROOT + "data/catalog/CanonicalCatalogDao.kt"
ROUTE = ROOT + "download/SoulseekDownloadRouting.kt"
TEST = "app/src/test/java/com/music/aria/download/SoulseekDownloadRoutingTest.kt"
BLOBS = {
    SESSION: ("0a48e5f934793d910f8ef5eb3b64656bd220f9ec", "2cd470f39be873f2f2ac7be9d5dceda83e06ae89"),
    DAO: ("87175029e62b3f18f54db0e8e986631690c231b6", "e6cfabc5d07c12d03078ff7208e30ae34ba488b1"),
    ROUTE: ("5d970cb869ccf10f1c101917da3699533822a174", "5da5b7406ec2160347c632331c5581b8ffdcd991"),
    TEST: ("24646ea730e154186b046118dd722311fbec8e55", "12d7d587bf71f5fd6db205a9e1c943e28caf4803"),
}

def git(*args):
    return subprocess.check_output(["git", *args], text=True)

def rep(s, a, b):
    if s.count(a) != 1:
        raise RuntimeError("Unexpected anchor: " + a[:100])
    return s.replace(a, b, 1)

def stage(path, content):
    Path(path).write_text(content, encoding="utf-8")
    git("add", "--", path)

def patch(path, changes):
    s = Path(path).read_text(encoding="utf-8")
    for a, b in changes:
        s = rep(s, a, b)
    stage(path, s)

def source(n, path):
    return git("show", f":{n}:{path}")

def main():
    if git("rev-parse", "HEAD").strip() != NATIVE or git("rev-parse", "MERGE_HEAD").strip() != AUX:
        raise RuntimeError("Unexpected integration parents")
    actual = set(git("diff", "--name-only", "--diff-filter=U").splitlines())
    if actual != set(BLOBS):
        raise RuntimeError(f"Unexpected conflicts: {sorted(actual)}")
    for path, (ours, theirs) in BLOBS.items():
        if git("rev-parse", f":2:{path}").strip() != ours or git("rev-parse", f":3:{path}").strip() != theirs:
            raise RuntimeError(f"Unreviewed source blob: {path}")

    s = source(2, SESSION)
    s = rep(s, "    private val activeTransfers = mutableSetOf<A0ObservedCandidateHandoff>()",
        "    private val activeTransfers = mutableSetOf<A0ObservedCandidateHandoff>()\n"
        "    private val activeAutoTransfers = mutableSetOf<A0ServerAssociatedTransfer>()")
    s = rep(s, "    @Synchronized fun generation(): Long = epoch",
        """    /** Capture permission at the queue boundary, not at a later worker. */
    @Synchronized fun admitAutoSession(gate: ProviderPolicyGate?): Long? =
        if (bindDownloadPermission(gate)) epoch else null

    @Synchronized fun isDownloadSessionCurrent(expected: Long): Boolean =
        epoch == expected && downloadAuthorized()

    @Synchronized fun registerAutoTransfer(
        transfer: A0ServerAssociatedTransfer, expectedGeneration: Long,
    ): Boolean {
        if (!isDownloadSessionCurrent(expectedGeneration)) {
            transfer.cancel()
            return false
        }
        activeAutoTransfers.add(transfer)
        return true
    }

    @Synchronized fun detachAutoTransfer(transfer: A0ServerAssociatedTransfer) {
        activeAutoTransfers.remove(transfer)
    }

    @Synchronized fun generation(): Long = epoch""")
    s = rep(s, "        val listeners = searchListeners.toList()",
        "        val automatic = activeAutoTransfers.toList()\n        val listeners = searchListeners.toList()")
    s = rep(s, "        activeTransfers.clear()\n        searchListeners.clear()",
        "        activeTransfers.clear()\n        activeAutoTransfers.clear()\n        searchListeners.clear()")
    s = rep(s, "        transfers.forEach { runCatching { it.cancel() } }",
        "        transfers.forEach { runCatching { it.cancel() } }\n"
        "        automatic.forEach { runCatching { it.cancel() } }")
    stage(SESSION, s)

    # Both sides add independent DAO methods at the same insertion point.
    s = Path(DAO).read_text(encoding="utf-8")
    regions = list(re.finditer(r"(?m)^<<<<<<< [^\n]+\n([\s\S]*?)^=======\n([\s\S]*?)^>>>>>>> [^\n]+\n", s))
    if len(regions) != 1:
        raise RuntimeError("Unexpected DAO conflict regions")
    r = regions[0]
    a, b = r.group(1), r.group(2)
    if "fun amsLandingCache(" not in a or "fun acquisitionRecordingSlots(" not in b or "fun acquisitionReleaseEvidence(" not in b:
        raise RuntimeError("Unreviewed DAO conflict")
    stage(DAO, s[:r.start()] + a.rstrip() + "\n\n" + b + s[r.end():])

    s = source(3, ROUTE)
    s = rep(s, "import java.text.Normalizer",
        "import com.music.aria.data.providers.ProviderRuntime\n"
        "import com.music.aria.acquisition.a0.SoulseekActiveSession\nimport java.text.Normalizer")
    s = rep(s, "        creditedArtists:List<String> = emptyList()\n    ):Decision {",
        """        creditedArtists:List<String> = emptyList(),
        providerAuthorized:Boolean = SoulseekActiveSession.bindDownloadPermission(
            ProviderRuntime.gateOrNull(),
        ),
    ):Decision {""")
    s = rep(s, "        if (!pilotAvailable) return Decision.Unavailable",
        "        if (!pilotAvailable || !providerAuthorized) return Decision.Unavailable")
    s = rep(s, "    ): PreparedManualSearch? {",
        """        providerAuthorized:Boolean = SoulseekActiveSession.bindDownloadPermission(
            ProviderRuntime.gateOrNull(),
        ),
    ): PreparedManualSearch? {""")
    s = rep(s, "val routed = route(artist, title, count, pilotAvailable, creditedArtists)",
        "val routed = route(artist, title, count, pilotAvailable, creditedArtists, providerAuthorized)")
    stage(ROUTE, s)

    s = source(3, TEST)
    s = re.sub(r'(SoulseekDownloadRouting\.route\([^\n]*?, (?:1|count), (?:true|false))(\))',
        r'\1, providerAuthorized = true\2', s)
    for a, b in [
        ('"A".repeat(400), "Song", 1, true\n', '"A".repeat(400), "Song", 1, true, providerAuthorized = true\n'),
        ('creditedArtists=listOf("ILLIT")\n', 'creditedArtists=listOf("ILLIT"), providerAuthorized = true\n'),
        ('pilotAvailable = true, creditedArtists = listOf("ILLIT"),', 'pilotAvailable = true, creditedArtists = listOf("ILLIT"), providerAuthorized = true,'),
        ('count = 5, pilotAvailable = true,\n', 'count = 5, pilotAvailable = true, providerAuthorized = true,\n'),
        ('count = 1, pilotAvailable = false,\n', 'count = 1, pilotAvailable = false, providerAuthorized = true,\n'),
    ]:
        s = rep(s, a, b)
    s = rep(s, "class SoulseekDownloadRoutingTest {", """class SoulseekDownloadRoutingTest {
    @Test fun canonicalDownloadOptOutBlocksManualSearchDespiteLegacyPilotAvailability() {
        assertEquals(SoulseekDownloadRouting.Decision.Unavailable,
            SoulseekDownloadRouting.route("Artist", "Track", 1, true,
                providerAuthorized = false))
        assertNull(SoulseekDownloadRouting.prepareManual(
            artist = "Artist", title = "Track", count = 1, pilotAvailable = true,
            providerAuthorized = false))
    }
""")
    stage(TEST, s)

    # Capture the session at enqueue. Worker only validates this generation;
    # never re-admit a revoked request after the user re-enables the provider.
    patch(ROOT + "download/Downloads.kt", [
        ("import com.music.aria.acquisition.a0.A0AndroidAutoConsent\n",
         "import com.music.aria.acquisition.a0.A0AndroidAutoConsent\n"
         "import com.music.aria.acquisition.a0.SoulseekActiveSession\n"
         "import com.music.aria.data.providers.ProviderRuntime\n"),
        ("        val sourceSongs:List<Song>,\n    )\n    private val autoRequests",
         "        val sourceSongs:List<Song>,\n        val downloadGeneration:Long,\n    )\n    private val autoRequests"),
        ("        val captured=entries.map { it.copy() }",
         """        val downloadGeneration=SoulseekActiveSession.admitAutoSession(
            ProviderRuntime.gateOrNull()) ?: run {
            Log.i(TAG,"soulseek_auto enqueue_refused reason=DOWNLOAD_PERMISSION_REQUIRED")
            return false
        }
        val captured=entries.map { it.copy() }"""),
        ("autoRequests[id]=AutoRequest(captured,quality,sourceSongs.toList())",
         "autoRequests[id]=AutoRequest(captured,quality,sourceSongs.toList(),downloadGeneration)"),
        ("userRequested=true,isCancelled={job?.isActive!=true},",
         "userRequested=true,isCancelled={job?.isActive!=true},\n"
         "                    admittedGeneration=request.downloadGeneration,"),
    ])
    patch(ROOT + "acquisition/a0/A0AndroidAutoAcquisitionEngine.kt", [
        ("        sourceSongs:List<Song> = emptyList(),",
         "        sourceSongs:List<Song> = emptyList(),\n        admittedGeneration:Long? = null,"),
        ("        val generation=SoulseekActiveSession.generation()",
         "        val generation=admittedGeneration ?:return gate(EngineGate.SESSION_STOP)\n"
         "        if(!SoulseekActiveSession.isDownloadSessionCurrent(generation))return gate(EngineGate.SESSION_STOP)"),
    ])
    for path, old, new in [
        (ROOT + "acquisition/a0/A0AndroidAutoAcquisitionEngine.kt",
         "SoulseekActiveSession.isCurrent(generation)", "SoulseekActiveSession.isDownloadSessionCurrent(generation)"),
        (ROOT + "acquisition/a0/A0AndroidAutoAcquisitionPort.kt",
         "SoulseekActiveSession.isCurrent(expectedGeneration)", "SoulseekActiveSession.isDownloadSessionCurrent(expectedGeneration)"),
    ]:
        s = Path(path).read_text(encoding="utf-8")
        expected = 2 if path.endswith("Engine.kt") else 1
        if s.count(old) != expected:
            raise RuntimeError("Unexpected generation guard count: " + path)
        stage(path, s.replace(old, new))

    # Auto discovery must use the admitted DOWNLOAD ticket for the complete
    # lifetime of all server, listener, direct and indirect peer sockets.
    for filename, count in [
        ("A0FreshAutoSearchTransport.kt", 1),
        ("A0FreshPeerFolderTransport.kt", 1),
        ("A0AutoAuthenticatedServer.kt", 1),
        ("A0FreshAuthenticatedAutoTransport.kt", 5),
        ("A0ManualRetainedCandidateTransfer.kt", 1),
    ]:
        path = ROOT + "acquisition/a0/" + filename
        text = Path(path).read_text(encoding="utf-8")
        old = "SoulseekActiveSession.isCurrent("
        if text.count(old) != count:
            raise RuntimeError("Unreviewed transport generation guards: " + path)
        stage(path, text.replace(old, "SoulseekActiveSession.isDownloadSessionCurrent("))

    patch(ROOT + "acquisition/a0/A0FreshAutoSearchTransport.kt", [
        ("            activeListener=listener\n            listener.soTimeout=750",
         """            activeListener=listener
            if(!SoulseekActiveSession.registerListener(listener,generation))
                throw IOException("Soulseek discovery listener revoked")
            listener.soTimeout=750"""),
        ("            fun publishParsed(reply:A0SoulseekSearchResponse,claimed:String):Boolean {\n",
         "            fun publishParsed(reply:A0SoulseekSearchResponse,claimed:String):Boolean {\n"
         "                if(stopped() || !readerGate.isOpen())return false\n"),
        ("            direct=A0DirectPeerSearchCollector { peer ->",
         """            direct=A0DirectPeerSearchCollector(
                admit={ peer -> SoulseekActiveSession.register(peer,generation) },
                release=SoulseekActiveSession::detach,
            ) { peer ->"""),
        ("                                    try {\n                                        workerStages.inStage(",
         """                                    try {
                                        if(!SoulseekActiveSession.register(peer,generation))
                                            throw IOException("Soulseek indirect peer revoked")
                                        if(stopped())throw IOException("Soulseek discovery revoked")
                                        workerStages.inStage("""),
        ("                                        activePeers.remove(peer)\n",
         "                                        runCatching {peer.close()}\n"
         "                                        SoulseekActiveSession.detach(peer)\n"
         "                                        activePeers.remove(peer)\n"),
        ("            runCatching{listener?.close()}\n            runCatching{direct?.cancel()}",
         "            runCatching{listener?.close()}\n"
         "            listener?.let(SoulseekActiveSession::detachListener)\n"
         "            runCatching{direct?.cancel()}"),
    ])
    patch(ROOT + "acquisition/a0/A0DirectPeerSearchCollector.kt", [
        ("    private val process: (Socket) -> Unit",
         """    private val admit: (Socket) -> Boolean = { true },
    private val release: (Socket) -> Unit = {},
    private val process: (Socket) -> Unit"""),
        ("        sockets.add(socket)\n",
         """        if (!admit(socket)) {
            runCatching { socket.close() }
            return false
        }
        sockets.add(socket)
"""),
        ("            sockets.remove(socket)\n            runCatching { socket.close() }\n            return false",
         "            finish(socket)\n            return false"),
        ("                sockets.remove(socket)\n                runCatching { socket.close() }",
         "                finish(socket)"),
        ("            sockets.remove(socket)\n            runCatching { socket.close() }\n        }\n        return accepted",
         "            finish(socket)\n        }\n        return accepted"),
        ("    /** Interrupt any in-flight reads before joining the P worker pool. */",
         """    /** Close before releasing; cancelled queued work may never execute its finally. */
    private fun finish(socket: Socket) {
        runCatching { socket.close() }
        if (sockets.remove(socket)) release(socket)
    }

    /** Interrupt any in-flight reads before joining the P worker pool. */"""),
        ("        sockets.toList().forEach { runCatching { it.close() } }",
         "        sockets.toList().forEach(::finish)"),
    ])
    patch("app/src/test/java/com/music/aria/acquisition/a0/A0DirectPeerSearchCollectorTest.kt", [
        ("class A0DirectPeerSearchCollectorTest {",
         """class A0DirectPeerSearchCollectorTest {
    @Test(timeout = 5000)
    fun queuedAndRunningPeersReleaseAuthorizationExactlyOnceWhenClosed() {
        val admitted = java.util.concurrent.ConcurrentHashMap.newKeySet<Socket>()
        val releases = java.util.concurrent.ConcurrentHashMap<Socket, AtomicInteger>()
        val unblock = CountDownLatch(1)
        val started = CountDownLatch(12)
        val collector = A0DirectPeerSearchCollector(
            admit = { admitted.add(it) },
            release = { socket ->
                check(socket.isClosed)
                releases.computeIfAbsent(socket) { AtomicInteger() }.incrementAndGet()
                admitted.remove(socket)
            },
        ) {
            started.countDown()
            unblock.await(3, TimeUnit.SECONDS)
        }
        val sockets = List(20) { Socket() }
        try {
            sockets.forEach { assertTrue(collector.offer(it)) }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            assertEquals(20, admitted.size)
            collector.closeSockets()
            assertTrue(sockets.all { it.isClosed })
            assertTrue(admitted.isEmpty())
            assertEquals(20, releases.size)
            unblock.countDown()
            assertTrue(collector.stop(2000))
            assertTrue(releases.values.all { it.get() == 1 })
        } finally {
            unblock.countDown()
            collector.cancel()
            sockets.forEach { it.close() }
        }
    }

    @Test fun deniedPeerNeverEntersTheWorkerQueue() {
        val processed = AtomicInteger()
        val released = AtomicInteger()
        val collector = A0DirectPeerSearchCollector(
            admit = { false },
            release = { released.incrementAndGet() },
        ) { processed.incrementAndGet() }
        val socket = Socket()
        try {
            assertFalse(collector.offer(socket))
            assertTrue(socket.isClosed)
            assertEquals(0, processed.get())
            assertEquals(0, released.get())
        } finally {
            collector.cancel()
            socket.close()
        }
    }
"""),
    ])

    # The dedicated live harness may only use the explicitly provisioned test
    # account. Acquire a real ProviderPolicyGate ticket in that isolated test;
    # never grant privileges to a production session or perform a live run here.
    patch("app/src/androidTest/java/com/music/aria/acquisition/live/SoulseekLiveSelectionTest.kt", [
        ("import com.music.aria.acquisition.a0.SoulseekCredentialVault\n",
         """import com.music.aria.acquisition.a0.SoulseekCredentialVault
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderCapabilityPolicy
import com.music.aria.data.providers.ProviderChoice
import com.music.aria.data.providers.ProviderDescriptor
import com.music.aria.data.providers.ProviderKey
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadiness
"""),
        ("            val generation=SoulseekActiveSession.generation()",
         """            val key=ProviderKey("soulseek")
            val gate=ProviderPolicyGate(ProviderCapabilityPolicy(
                listOf(ProviderDescriptor(key,setOf(ProviderCapability.DOWNLOAD),ProviderReadiness.READY)),
                mapOf(ProviderCapability.DOWNLOAD to listOf(ProviderChoice(key,true,0))),
            ))
            val generation=checkNotNull(SoulseekActiveSession.admitAutoSession(gate))"""),
        ("        } finally { vault.forget() }",
         """        } finally {
            SoulseekActiveSession.bindDownloadPermission(null)
            vault.forget()
        }"""),
    ])
    path = "app/src/androidTest/java/com/music/aria/acquisition/live/SoulseekLiveSelectionTest.kt"
    text = Path(path).read_text(encoding="utf-8")
    if text.count("SoulseekActiveSession.isCurrent(generation)") != 4:
        raise RuntimeError("Unreviewed live harness checkpoints")
    stage(path, text.replace("SoulseekActiveSession.isCurrent(generation)",
        "SoulseekActiveSession.isDownloadSessionCurrent(generation)"))

    # The global gate exposed exactly three inherited trailing-space lines.
    # Correct only those reviewed lines, not arbitrary formatting or literals.
    for path, number, expected in [
        (ROOT + "acquisition/a0/A0AutoAcquisitionExecutor.kt", 82,
         "        /** In-memory only, never logged or persisted. */ "),
        ("app/src/test/java/com/music/aria/acquisition/a0/A0CanonicalAcquisitionIntentTest.kt", 25,
         '            requestedAlbum = "Blue Sky", '),
        ("app/src/test/java/com/music/aria/acquisition/a0/A0SearchTicketRegistryTest.kt", 47, "    "),
    ]:
        text = Path(path).read_text(encoding="utf-8")
        lines = text.splitlines(keepends=True)
        if lines[number - 1].rstrip("\n") != expected:
            raise RuntimeError("Unexpected whitespace line: " + path)
        lines[number - 1] = expected.rstrip() + "\n"
        stage(path, "".join(lines))

    # A revoked queued request must not become current even after a new
    # explicit request binds a newly authorized ticket.
    patch("app/src/test/java/com/music/aria/acquisition/a0/SoulseekActiveSessionPolicyTest.kt", [
        ("    @After fun cleanUp() { SoulseekActiveSession.bindDownloadPermission(null) }",
         """    @After fun cleanUp() { SoulseekActiveSession.bindDownloadPermission(null) }

    @Test fun queuedAutomaticGenerationCannotBeRestoredByReenable() {
        val gate = ProviderPolicyGate(policy(true))
        val original = requireNotNull(SoulseekActiveSession.admitAutoSession(gate))
        assertTrue(SoulseekActiveSession.isDownloadSessionCurrent(original))
        val socket = Socket()
        val listener = ServerSocket(0)
        try {
            assertTrue(SoulseekActiveSession.register(socket, original))
            assertTrue(SoulseekActiveSession.registerListener(listener, original))
            val active = A0ServerAssociatedTransfer()
            assertTrue(SoulseekActiveSession.registerAutoTransfer(active, original))
            gate.replace(policy(false))
            assertTrue(socket.isClosed)
            assertTrue(listener.isClosed)
            assertFalse(SoulseekActiveSession.isDownloadSessionCurrent(original))
            assertFalse(SoulseekActiveSession.registerAutoTransfer(A0ServerAssociatedTransfer(), original))
            gate.replace(policy(true))
            val fresh = requireNotNull(SoulseekActiveSession.admitAutoSession(gate))
            assertTrue(fresh != original)
            assertFalse(SoulseekActiveSession.isDownloadSessionCurrent(original))
            assertTrue(SoulseekActiveSession.isDownloadSessionCurrent(fresh))
            var committed = false
            try {
                SoulseekActiveSession.commitIfCurrent(original) { committed = true }
            } catch (_: java.io.IOException) { }
            assertFalse(committed)
        } finally {
            socket.close()
            listener.close()
        }
    }"""),
    ])

    if git("diff", "--name-only", "--diff-filter=U").strip():
        raise RuntimeError("Unresolved files")
    print("Resolved four pinned conflicts and staged queue/session authorization.", flush=True)
    # Stream diagnostics even on failure; check_output used to hide stdout.
    subprocess.run(["git", "diff", "--cached", "--check"], check=True)

if __name__ == "__main__":
    main()
