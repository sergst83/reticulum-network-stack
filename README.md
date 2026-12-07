# JReticulum — Java Implementation of Reticulum Protocol / Реализация Reticulum на Java

> ⚙️ Java-реализация [Reticulum](https://github.com/markqvist/Reticulum) — децентрализованного сетевого стека для автономных mesh-сетей. Поддерживает шифрование, маршрутизацию, announce, работу через (TCP, local, backbone).
> 
> ⚙️ Java implementation of [Reticulum](https://github.com/markqvist/Reticulum) — decentralized network stack for offline-first mesh networks. Supports encryption, routing, service discovery, and multiple interfaces (TCP, local, backbone).

![License](https://img.shields.io/badge/license-MIT-blue.svg)
![Java 11+](https://img.shields.io/badge/Java-11%2B-orange)
![Maven Build](https://img.shields.io/badge/build-Maven-informational)

---

## 📌 Что такое Reticulum? / What is Reticulum?

[Reticulum](https://markqvist.github.io/Reticulum/manual/) — это защищённый, децентрализованный протокол связи, разработанный Mark Qvist. Он позволяет строить **P2P-сети без интернета**, используя любые двунаправленные каналы: Wi-Fi, LoRa, BLE, Serial, TCP и др.

JReticulum — это **чистая Java-реализация** этого протокола, подходящая для:

- Android-приложений
- Серверных приложений
- IoT-устройств
- Систем экстренной связи

[Reticulum](https://markqvist.github.io/Reticulum/manual/) is a secure, decentralized communication protocol developed by Mark Qvist. It allows you to build **P2P networks without the internet** using any bidirectional channels: Wi-Fi, LoRa, BLE, Serial, TCP, and more. 

JReticulum is a **pure Java implementation** of this protocol, suitable for:

- Android applications
- Server applications
- IoT devices
- Emergency communication systems
---

## 🧱 Возможности / Features

✅ **Реализовано:**

- Полная система пакетов (`Packet`, `DataPacket`, `TPacket`)
  Packet system with headers, context, flags
- Криптография:Cryptography:
  - Curve25519 (Bouncy Castle)
  - Fernet (com.macasaet.fernet-java8)
  - SHA-256, HMAC
- Интерфейсы:
  - TCP (`TCPServerInterface`, `TCPClientInterface`)
  - Локальные соединения (`LocalServerInterface`, `LocalClientInterface`)
  - Автообнаружение (`AutoInterface`)
  - Backbone-тоннели (удалённое подключение)
- Транспортный слой:
  - Маршрутизация
  - Announce и распространение путей
  - Обработка ресурсов
- Хранение:
  - Nitrite (встроенная NoSQL БД)
  - Файловое хранилище (`storage/`)
- Конфигурация:
  - YAML (`snakeyaml`)
  - Поддержка `config.yml`
- Сериализация:
  - Jackson (JSON/YAML)
  - MessagePack (`jackson-dataformat-msgpack`)
  - JBBP (для бинарных заголовков)
- Сетевой ввод/вывод:
  - Netty (через `netty-all`)
- Логирование:
  - Log4j2 + SLF4J
- Адресация:
  - IP-адреса через `ipaddress` (поддержка IPv4/IPv6)

✅ **Implemented:**

- Full packet system (`Packet`, `DataPacket`, `TPacket`)
  Packet system with headers, context, flags
- Cryptography:
  - Curve25519 (Bouncy Castle)
  - Fernet (com.macasaet.fernet-java8)
  - SHA-256, HMAC
- Interfaces:
  - TCP (`TCPServerInterface`, `TCPClientInterface`)
  - Local connections (`LocalServerInterface`, `LocalClientInterface`)
  - Auto-discovery (`AutoInterface`)
  - Backbone tunnels (remote connection)
- Transport layer:
  - Routing
  - Announce and propagate paths
  - Resource handling
- Storage:
  - Nitrite (built-in NoSQL DB)
  - File storage (`storage/`)
- Configuration:
  - YAML (`snakeyaml`)
  - Support for `config.yml`
- Serialization:
  - Jackson (JSON/YAML)
  - MessagePack (`jackson-dataformat-msgpack`)
  - JBBP (for binary headers)
- Network I/O:
  - Netty (via `netty-all`)
- Logging:
  - Log4j2 + SLF4J
- Addressing:
  - IP addresses via `ipaddress` (IPv4/IPv6 support)
---

## 🚀 Быстрый старт / Quick Start

### 1. Добавьте зависимость / Add to `pom.xml`

```xml
<dependency>
  <groupId>io.github.sergst83</groupId>
  <artifactId>reticulum-network-stack</artifactId>
  <version>1.7.1</version>
  <scope>compile</scope>
</dependency>
```

### или соберите локально / or build locally

   ```bash 
git clone https://github.com/yourname/reticulum-network-stack.git
cd reticulum-network-stack
mvn clean install
   ````
### 2. Запустите сервер / Start Server

   ```java
   // examples/ReticulumServer.java
package examples;

import io.reticulum.Reticulum;
import io.reticulum.destination.Destination;
import io.reticulum.destination.DestinationType;
import io.reticulum.destination.Direction;
import io.reticulum.identity.Identity;
import io.reticulum.packet.Packet;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;

import static io.reticulum.destination.ProofStrategy.PROVE_ALL;
import static java.nio.charset.StandardCharsets.UTF_8;

public class ReticulumServer {
    private static final Logger log = LogManager.getLogger(ReticulumServer.class);

    public static void main(String[] args) throws Exception {
        // Create config directory and identity if they don't exist
        var configDir = Path.of("server_config");
        Files.createDirectories(configDir);
        var identityPath = configDir.resolve("identity");
        Identity identity;
        if (Files.exists(identityPath)) {
            identity = Identity.fromFile(identityPath);
        } else {
            var newIdentity = new Identity();
            Files.write(identityPath, newIdentity.toBytes());
            identity = newIdentity;
        }

        // Initialize Reticulum — this starts all configured interfaces automatically
        var reticulum = new Reticulum(configDir.toString());

        // Create a destination that listens for incoming packets
        var destination = new Destination(identity, Direction.IN, DestinationType.SINGLE, "myapp", "service");
        destination.setProofStrategy(PROVE_ALL);

        // Register a packet handler — receives (data, packet)
        destination.setPacketCallback((data, packet) -> {
            log.info("Received {} bytes from {}", data != null ? data.length : 0,
                    packet.getDestination() != null ? "link" : "network");

            // Echo back
            var reply = new Packet(packet.getDestination(), "echo: " + new String(data, UTF_8));
            reply.send();
        });

        // Announce so peers can discover us
        destination.announce();
        log.info("Server ready. Destination: {}", destination.getHexHash());

        // Keep alive
        Thread.currentThread().join();
    }
}
   ```

### 3. Подключитесь с клиента / Connect from Client

   ```java
// examples/ReticulumClient.java
package examples;

import io.reticulum.Reticulum;
import io.reticulum.Transport;
import io.reticulum.destination.Destination;
import io.reticulum.destination.DestinationType;
import io.reticulum.destination.Direction;
import io.reticulum.identity.Identity;
import io.reticulum.packet.Packet;
import org.apache.commons.codec.binary.Hex;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static io.reticulum.destination.IdentityKnownDestination.recall;
import static java.nio.charset.StandardCharsets.UTF_8;

public class ReticulumClient {
    public static void main(String[] args) throws Exception {
        var configDir = Path.of("client_config");
        Files.createDirectories(configDir);
        var identityPath = configDir.resolve("identity");
        Identity identity;
        if (Files.exists(identityPath)) {
            identity = Identity.fromFile(identityPath);
        } else {
            var newIdentity = new Identity();
            Files.write(identityPath, newIdentity.toBytes());
            identity = newIdentity;
        }

        var reticulum = new Reticulum(configDir.toString());
        var transport = Transport.getInstance();

        // The server's destination hash — in practice learned via announce
        // Replace with the actual hex hash from the server's getHexHash()
        byte[] serverHash = Hex.decodeHex("00000000000000000000000000000000".toCharArray());

        // Wait for a path to the server
        if (!transport.awaitPath(serverHash, 10_000, null)) {
            System.err.println("No path to server");
            return;
        }

        // Recall the server's identity from the announce
        var serverIdentity = recall(serverHash);
        if (serverIdentity == null) {
            System.err.println("Could not recall server identity");
            return;
        }

        // Create an outgoing destination to the server
        var serverDestination = new Destination(
                serverIdentity, Direction.OUT, DestinationType.SINGLE, "myapp", "service");

        // Establish a link to the server
        var link = new io.reticulum.link.Link(serverDestination);
        var established = new CountDownLatch(1);
        link.setLinkEstablishedCallback(l -> {
            System.out.println("Link established, RTT: " + l.getRtt() + "ms");
            established.countDown();
        });

        if (!established.await(10, TimeUnit.SECONDS)) {
            System.err.println("Link not established");
            return;
        }

        // Send a packet with receipt
        var packet = new Packet(link, "Hello from client!".getBytes(UTF_8));
        var receipt = packet.send();
        if (receipt != null) {
            var delivered = new CountDownLatch(1);
            receipt.setDeliveryCallback(r -> {
                System.out.println("Packet delivered! RTT: " + r.getRtt() + "ms");
                delivered.countDown();
            });
            delivered.await(10, TimeUnit.SECONDS);
        }

        link.teardown();
        reticulum.exitHandler();
    }
}
```
---
### 🛠 Требования / Requirements

- Java 11+
- Maven 3.6+
- Для Android: API 24+ (рекомендуется)
- Разрешения (если используется Wi-Fi/BLE): CHANGE_WIFI_STATE, BLUETOOTH

### 📁 Структура проекта / Project Structure

```
src/main/java/io/reticulum/
├── Reticulum.java              — основной класс / the main class
├── Transport.java              — транспортный слой / transport layer
├── destination/                — точки назначения / destination points
├── identity/                   — ключи и идентичности / keys and identities
├── interfaces/                 — сетевые интерфейсы / network interfaces
├── packet/                     — пакеты и сериализация / packages and serialization
├── resource/                   — передача файлов / file transfer
├── storage/                    — хранение (Nitrite + файлы) / storage (Nitrite + files)
├── utils/                      — вспомогательные утилиты / auxiliary utilities
└── config/                     — загрузка config.yml / loading config.yml
```

### 📄 Лицензия / License

[MIT](http://www.opensource.org/licenses/mit-license.php)

### 🤝 Участие / Contributing

Приветствуются:

- Баг-репорты
- Фичи
- Документация
- Примеры
- Создавайте вопросы или пул-реквесты!

Welcome to:

- Bug reports
- Features
- Documentation
- Examples
- Create questions or pull requests!

### 📚 Полезные ссылки / Links

- [Reticulum](https://reticulum.network/) Manual (EN)
- [LXMF](https://github.com/markqvist/LXMF) Specification (EN)
- GitHub: [JReticulum](https://github.com/sergst83/reticulum-network-stack)
- [LXMF (Java)](https://github.com/jschulthess/lightweight-extensible-message-format) (EN)
- [LXST (Java)](https://github.com/jschulthess/lightweight-extensible-signal-transport) (EN)

---

## 🔄 Совместимость / Compatibility

> ⚠️ **Wire compatibility target:** Python RNS **1.6.2** (was 1.5.2).
>
> 🇷🇺 **Цель wire-совместимости:** Python RNS **1.6.2** (ранее 1.5.2).

JReticulum 1.7.1 проходит полный набор livetest-ов против Python RNS 1.6.2 — все 17 шагов покрывают Packet, Link, Channel, Buffer, Resource API, encryption types и edge-cases.

Создано с ❤️ для децентрализованной связи. \
Built with ❤️ for decentralized communication.
