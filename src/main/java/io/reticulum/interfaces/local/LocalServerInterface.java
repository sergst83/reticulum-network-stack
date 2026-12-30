package io.reticulum.interfaces.local;

import io.reticulum.Transport;
import io.reticulum.interfaces.AbstractConnectionInterface;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicInteger;

import static io.reticulum.interfaces.InterfaceMode.MODE_FULL;

@Slf4j
public class LocalServerInterface extends AbstractConnectionInterface {

    private final ServerSocket server;
    @Getter
    private final AtomicInteger clients = new AtomicInteger(0);

    /** The address the shared-instance listener is bound to (loopback only). */
    public InetAddress getListenAddress() {
        return server.getInetAddress();
    }

    /** Stop accepting and release the shared-instance listener socket. */
    public void closeListener() {
        try {
            server.close();
        } catch (IOException e) {
            log.debug("Could not close shared-instance listener", e);
        }
    }

    public LocalServerInterface(int port) throws IOException {
        this.IN = true;
        this.OUT = false;
        this.interfaceName = "Reticulum";
        this.interfaceMode = MODE_FULL;
        // The shared-instance listener binds to loopback only, as the reference
        // does. Listening on all addresses let any host reach the port, and a
        // plain TCP connection was enough to make the node exit on its next
        // packet. Remote peers never used it anyway.
        this.server = new ServerSocket(port, 50, InetAddress.getLoopbackAddress());
        this.server.setReuseAddress(true);
        this.bitrate = 1_000_000_000;
        this.hwMtu = 262_144;
        this.online.set(true);
    }

    @Override
    public void run() {
        while (!server.isClosed()) {
            try {
                // Keep the accepted socket open: it backs the spawned client
                // interface. Closing it here (as before) dropped every client
                // connection immediately after accept.
                incomingConnection(server.accept());
            } catch (IOException e) {
                log.error("Error while accept socket", e);
            }
        }
    }

    private void incomingConnection(Socket socket) {
        var spawnedInterface = new LocalClientInterface(interfaceName, socket);
        spawnedInterface.setIN(IN);
        spawnedInterface.setOUT(OUT);
        spawnedInterface.setParentInterface(this);
        spawnedInterface.inheritTrafficControl(this);
        spawnedInterface.setBitrate(bitrate);
        spawnedInterface.optimiseMtu();
        log.trace("Accepting new connection to shared instance: {}", spawnedInterface.getInterfaceName());
        Transport.getInstance().getInterfaces().add(spawnedInterface);
        Transport.getInstance().getLocalClientInterfaces().add(spawnedInterface);
        clients.incrementAndGet();
        spawnedInterface.start();
    }

    // The listening side *is* the local shared instance, so Transport can
    // correct the hop count for connections accepted here (and their spawned
    // clients report isConnectedToSharedInstance() == false).
    @Override
    public boolean isLocalSharedInstance() {
        return true;
    }

    @Override
    public void processIncoming(byte[] data) {

    }

    @Override
    public void processOutgoing(byte[] data) {
        //pass
    }

    @Override
    public void launch() {
        start();
    }

    /** {@code LocalInterface.AUTOCONFIGURE_MTU = True} in the reference. */
    @Override
    public boolean isAutoconfigureMtu() {
        return true;
    }
}