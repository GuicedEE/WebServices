// SPDX-License-Identifier: Apache-2.0
package com.guicedee.webservices.test;

import com.guicedee.client.IGuiceContext;
import com.guicedee.webservices.WSContext;
import org.apache.cxf.BusFactory;
import org.junit.jupiter.api.Test;

import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Owner-level evidence for GuicedEE/GuicedVertxWeb#4 (SOAP web services): configuration A publishes a service
 * under its own base path, answers a SOAP call and is destroyed; configuration B publishes a different service under
 * a different base path on another port. A's registration, base path, transport factory and CXF bus must not
 * survive into B.
 */
public class WebServicesResetTest {
    private static final String HOST = "127.0.0.1";
    private static final String HELLO = """
            <soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/"
                              xmlns:hel="http://test.webservices.guicedee.com/hello">
               <soapenv:Header/><soapenv:Body><hel:sayHello><name>reset</name></hel:sayHello></soapenv:Body>
            </soapenv:Envelope>""";
    private static final String ADD = """
            <soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/"
                              xmlns:calc="http://test.webservices.guicedee.com/calculator">
               <soapenv:Header/><soapenv:Body><calc:add><a>20</a><b>22</b></calc:add></soapenv:Body>
            </soapenv:Envelope>""";

    private static int freePort() throws Exception {
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName(HOST))) {
            return socket.getLocalPort();
        }
    }

    private static void start(int port) throws Exception {
        System.setProperty("HTTP_PORT", Integer.toString(port));
        IGuiceContext.registerModule(WebServicesResetTest.class);
        var context = IGuiceContext.instance();
        context.inject();
        context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(15, TimeUnit.SECONDS);
    }

    private static HttpResponse<String> soap(HttpClient client, int port, String path, String body) throws Exception {
        return client.send(
                HttpRequest.newBuilder(URI.create("http://" + HOST + ":" + port + path))
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .header("Content-Type", "text/xml; charset=utf-8")
                        .header("SOAPAction", "")
                        .timeout(Duration.ofSeconds(10))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static void assertRefused(int port) throws Exception {
        try (var closed = new Socket()) {
            assertThrows(ConnectException.class, () -> closed.connect(new InetSocketAddress(HOST, port), 3000));
        }
    }

    @Test
    void endpointsBasePathTransportAndBusDoNotSurviveDestroy() throws Exception {
        Map<String, String> previous = new HashMap<>();
        for (String key : new String[] {"HTTP_HOST", "HTTP_PORT", "HTTP_ENABLED", "HTTPS_ENABLED", "GUICEDEE_DISCOVERY_MODE"})
            previous.put(key, System.getProperty(key));
        System.setProperty("GUICEDEE_DISCOVERY_MODE", "spi");
        System.setProperty("HTTP_HOST", HOST);
        System.setProperty("HTTP_ENABLED", "true");
        System.setProperty("HTTPS_ENABLED", "false");
        int portA = freePort();
        int portB;
        do {
            portB = freePort();
        } while (portB == portA);
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
            // ---- A: hello under /ws-a/
            WSContext.baseWSUrl = "/ws-a";
            WSContext.registerEndpoint(HelloServiceImpl.class);
            start(portA);
            var helloA = soap(client, portA, "/ws-a/HelloServiceImpl", HELLO);
            assertEquals(200, helloA.statusCode(), helloA.body());
            assertTrue(helloA.body().contains("Hello reset"));
            var factoryA = WSContext.getTransportFactory();
            assertNotNull(factoryA);
            var busA = BusFactory.getDefaultBus(false);
            assertNotNull(busA);

            IGuiceContext.instance().destroy();
            assertRefused(portA);
            assertNull(WSContext.getTransportFactory(), "A's transport factory survived destroy");
            assertTrue(WSContext.getRegisteredEndpoints().isEmpty(), "A's endpoint registration survived destroy");
            assertEquals("/WebServices", WSContext.baseWSUrl, "A's base path survived destroy");
            assertNotSame(busA, BusFactory.getDefaultBus(false), "A's CXF bus is still the JVM default");
            assertEquals(org.apache.cxf.Bus.BusState.SHUTDOWN, busA.getState(), "A's CXF bus was never shut down");

            // ---- B: calculator under /ws-b/
            WSContext.baseWSUrl = "/ws-b";
            WSContext.registerEndpoint(CalculatorService.class);
            start(portB);
            assertRefused(portA);
            var addB = soap(client, portB, "/ws-b/CalculatorService", ADD);
            assertEquals(200, addB.statusCode(), addB.body());
            assertTrue(addB.body().contains("42"));
            assertNotSame(factoryA, WSContext.getTransportFactory());
            assertEquals(404, soap(client, portB, "/ws-b/HelloServiceImpl", HELLO).statusCode(), "A's service answered in B");
            assertEquals(404, soap(client, portB, "/ws-a/HelloServiceImpl", HELLO).statusCode(), "A's path answered in B");
        } finally {
            try {
                IGuiceContext.instance().destroy();
            } finally {
                WSContext.baseWSUrl = "/WebServices";
                WSContext.getRegisteredEndpoints().clear();
                previous.forEach((key, value) -> {
                    if (value == null) System.clearProperty(key);
                    else System.setProperty(key, value);
                });
            }
        }
    }
}
