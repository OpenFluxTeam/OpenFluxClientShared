package io.openflux.desktop

import io.openflux.app.TestConnection
import io.openflux.app.home.HomeModel
import io.openflux.app.testContainer
import io.openflux.desktop.core.IpcCodec
import io.openflux.desktop.core.IpcMessage
import io.openflux.desktop.model.AppSettings
import io.openflux.desktop.model.ConnectionMode
import io.openflux.desktop.model.ConnectionState
import io.openflux.desktop.model.CoreConfig
import io.openflux.desktop.model.CorePaths
import io.openflux.desktop.model.ExtraTransport
import io.openflux.desktop.model.Profile
import io.openflux.desktop.model.TransportRoutingMode
import io.openflux.desktop.model.TransportType
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TransportRoutingTest {
    private val paths = CorePaths("C:/rt/key", "C:/rt/p.conf", "C:/cfg/cookies/p.json", "C:/rt/ipc.sock")
    private val secret = "f".repeat(64)

    @Test
    fun coreConfigEmitsRoutingModeAndExcludesFluxFast() {
        assertEquals(null, TransportType.fromCli("fluxfast"))
        val profile = Profile(
            id = "p1",
            name = "Multi",
            transport = TransportType.DIRECT,
            value = "203.0.113.10:8445",
            secret = secret,
            session = true,
            routingMode = TransportRoutingMode.AGGREGATE,
            extras = listOf(ExtraTransport(TransportType.MAILRU, "https://cloud.mail.ru/public/demo/123", priority = 90)),
        )
        val conf = CoreConfig.build(profile, AppSettings(), paths).conf!!
        assertTrue("RoutingMode = aggregate" in conf, conf)
        assertTrue("[Transport mailru]" in conf, conf)
        assertTrue("URL = https://cloud.mail.ru/public/demo/123" in conf, conf)

        val manual = profile.copy(routingMode = TransportRoutingMode.MANUAL, selectedTransport = "mailru")
        val manualConf = CoreConfig.build(manual, AppSettings(), paths).conf!!
        assertTrue("RoutingMode = manual" in manualConf, manualConf)
        assertTrue("SelectedTransport = mailru" in manualConf, manualConf)

        val exitConf = CoreConfig.build(profile, AppSettings(mode = ConnectionMode.Exit, exitDirectPort = 9001), paths).conf!!
        assertTrue("Listen = 0.0.0.0:9001" in exitConf, exitConf)
        assertTrue("[Transport mailru]" in exitConf, exitConf)
    }

    @Test
    fun ipcCodecDecodesRichStatusAndEncodesCommands() {
        val statusJson = """
            {
              "running": true,
              "connected": true,
              "bytes_in": 4096,
              "bytes_out": 1024,
              "uptime_ms": 5000,
              "active": "mailru",
              "active_all": ["mailru"],
              "routing_mode": "balancer",
              "selected": "mailru",
              "transports": [
                {
                  "name": "direct",
                  "type": "direct",
                  "connected": true,
                  "heard": true,
                  "active": false,
                  "ping_ms": 48,
                  "rx_bps": 100,
                  "tx_bps": 50,
                  "probe_up_bps": 1048576,
                  "probe_down_bps": 2097152,
                  "priority": 100
                },
                {
                  "name": "mailru",
                  "type": "mailru",
                  "connected": true,
                  "heard": true,
                  "active": true,
                  "ping_ms": 19,
                  "rx_bps": 2048,
                  "tx_bps": 512,
                  "priority": 90
                }
              ]
            }
        """.trimIndent()
        val frame = IpcCodec.encodeFrame(IpcCodec.STATUS, statusJson)
        val msg = IpcCodec.readMessage(ByteArrayInputStream(frame)) as IpcMessage.Status
        assertEquals("balancer", msg.status.routingMode)
        assertEquals("mailru", msg.status.selected)
        assertEquals(2, msg.status.transports.size)
        assertEquals(19L, msg.status.transports[1].pingMs)
        assertEquals(2097152L, msg.status.transports[0].probeDownBps)

        val cmdBytes = IpcCodec.encodeCommand(io.openflux.desktop.core.IpcCommand("set_routing_mode", mapOf("mode" to "manual", "selected" to "direct")))
        assertEquals(IpcCodec.COMMAND, cmdBytes[4].toInt() and 0xff)
    }

    @Test
    fun legacyProfileJsonDefaultsToBalancer() {
        val json = """{"id":"old","name":"Legacy","transport":"vyandex","value":"https://docs.yandex.ru/edit/d/x"}"""
        val profile = Json { ignoreUnknownKeys = true }.decodeFromString(Profile.serializer(), json)
        assertEquals(TransportRoutingMode.BALANCER, profile.routingMode)
        assertEquals("", profile.selectedTransport)
    }

    @Test
    fun homeModelPersistsAndPushesLiveRoutingMode() {
        val calls = mutableListOf<Triple<String, TransportRoutingMode, String>>()
        val base = TestConnection()
        val conn = object : io.openflux.desktop.service.ConnectionService by base {
            override fun setRoutingMode(mode: TransportRoutingMode, selected: String) {
                calls += Triple("mode", mode, selected)
            }
            override fun pingTransports(name: String) {
                calls += Triple("ping:$name", TransportRoutingMode.BALANCER, "")
            }
            override fun speedTestTransport(name: String) {
                calls += Triple("speed:$name", TransportRoutingMode.BALANCER, "")
            }
        }
        val c = testContainer(connection = conn)
        val p = Profile(
            id = "p",
            name = "Multi",
            transport = TransportType.DIRECT,
            value = "203.0.113.10:8445",
            secret = secret,
            session = true,
            extras = listOf(ExtraTransport(TransportType.CUPSONLINE, "")),
        )
        c.profiles.upsert(p)
        base.state.value = ConnectionState.Connected(p, ConnectionMode.Client, 100L)

        val m = HomeModel(c)
        m.setRoutingMode(p, TransportRoutingMode.MANUAL, "cupsonline")
        val saved = c.profiles.profiles.value.single()
        assertEquals(TransportRoutingMode.MANUAL, saved.routingMode)
        assertEquals("cupsonline", saved.selectedTransport)
        m.pingTransports("direct")
        m.speedTestTransport("cupsonline")

        assertEquals(
            listOf(
                Triple("mode", TransportRoutingMode.MANUAL, "cupsonline"),
                Triple("ping:direct", TransportRoutingMode.BALANCER, ""),
                Triple("speed:cupsonline", TransportRoutingMode.BALANCER, ""),
            ),
            calls,
        )
    }
}
