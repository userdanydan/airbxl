package com.dan.airbxl.server

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Le réveil anticipé du cron (CronWaker) parle au Worker Cloudflare : on vérifie le contrat HTTP (POST /wake
 * + secret) contre un faux Worker local (serveur HTTP du JDK, sur 127.0.0.1 : pas de vrai réseau), et qu'un
 * Worker absent ou en erreur ne fait jamais échouer la requête de l'utilisateur.
 */
class HttpCronWakerTest {
    private data class Received(val method: String, val path: String, val secret: String?)

    private val received = mutableListOf<Received>()
    private val requestArrived = CountDownLatch(1)
    private var status = 204
    private val worker = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            synchronized(received) { received += Received(ex.requestMethod, ex.requestURI.path, ex.requestHeaders.getFirst("X-Cron-Secret")) }
            ex.sendResponseHeaders(status, -1)
            ex.close()
            requestArrived.countDown()
        }
        start()
    }
    private val url = "http://127.0.0.1:${worker.address.port}"

    @AfterEach
    fun stop() = worker.stop(0)

    @Test
    fun `réveil - POST sur wake avec le secret du cron`() {
        HttpCronWaker("$url/", "s3cret").wakeSoon() // la barre finale de l'URL configurée est tolérée
        assertTrue(requestArrived.await(5, TimeUnit.SECONDS), "le Worker n'a rien reçu")
        assertEquals(listOf(Received("POST", "/wake", "s3cret")), received)
    }

    @Test
    fun `sans URL ou sans secret configurés, aucun appel`() {
        HttpCronWaker("", "s3cret").wakeSoon()
        HttpCronWaker(url, "").wakeSoon()
        assertTrue(!requestArrived.await(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun `Worker en erreur ou injoignable - la requête de l'utilisateur n'échoue pas`() {
        status = 500
        HttpCronWaker(url, "s3cret").wakeSoon()
        assertTrue(requestArrived.await(5, TimeUnit.SECONDS))
        worker.stop(0)
        HttpCronWaker(url, "s3cret").wakeSoon() // connexion refusée : seulement journalisé
    }
}
