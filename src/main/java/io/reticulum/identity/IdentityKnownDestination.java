package io.reticulum.identity;

import com.fasterxml.jackson.annotation.JsonAlias;
import io.reticulum.Transport;
import io.reticulum.cryptography.Stamp;
import io.reticulum.destination.Destination;
import io.reticulum.packet.Packet;
import io.reticulum.storage.Storage;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.codec.binary.Hex;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static io.reticulum.constant.IdentityConstant.EXTHEADERLENGTH;
import static io.reticulum.constant.IdentityConstant.EXTPAYLOADLENGTH;
import static io.reticulum.constant.IdentityConstant.EXTPAYLOADMARKER;
import static io.reticulum.constant.IdentityConstant.KEYSIZE;
import static io.reticulum.constant.IdentityConstant.NAME_HASH_LENGTH;
import static io.reticulum.constant.IdentityConstant.RATCHETSIZE;
import static io.reticulum.constant.IdentityConstant.SIGLENGTH;
import static io.reticulum.constant.IdentityConstant.STAMPLENGTH;
import static io.reticulum.constant.ReticulumConstant.TRUNCATED_HASHLENGTH;
import static io.reticulum.constant.TransportConstant.DESTINATION_COST;
import static io.reticulum.constant.TransportConstant.STAMPS_ENABLED;
import static io.reticulum.constant.TransportConstant.STAMPS_ENFORCED;
import static io.reticulum.constant.TransportConstant.STAMP_COST_CAP;
import static io.reticulum.packet.ContextType.FLAG_SET;
import static io.reticulum.packet.PacketType.ANNOUNCE;
import static io.reticulum.utils.IdentityUtils.concatArrays;
import static io.reticulum.utils.IdentityUtils.fullHash;
import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;
import static java.util.Objects.requireNonNullElse;
import static lombok.AccessLevel.PRIVATE;
import static org.apache.commons.lang3.ArrayUtils.subarray;
import static org.apache.commons.lang3.BooleanUtils.isFalse;

/**
 * This class is used to manage identities in Reticulum. It provides methods
 * for encryption, decryption, signatures and verification, and is the basis
 * for all encrypted communication over Reticulum networks.
 */
@NoArgsConstructor(access = PRIVATE)
@Slf4j
public class IdentityKnownDestination {

    static final Map<String, DestinationData> KNOWN_DESTINATIONS = new ConcurrentHashMap<>();

    // TODO: Improve the storage method so we don't have to
    // deserialize and serialize the entire table on every
    // save, but the only changes. It might be possible to
    // simply overwrite on exit now that every local client
    // disconnect triggers a data persist.
    public static void saveKnownDestinations() {
        var start = System.currentTimeMillis();
        log.debug("saving known destinations to storage... {}", KNOWN_DESTINATIONS.keySet().size());
        Storage.getInstance().saveKnownDestinations(KNOWN_DESTINATIONS.values());
        log.debug("Saved known destinations to storage in {} ms.", System.currentTimeMillis() - start);
    }

    public static void loadKnownDestinations() {
        var destinations = Storage.getInstance().loadKnownDestinations();
        KNOWN_DESTINATIONS.putAll(destinations);
        log.info("Loaded {} known destination from storage", destinations.size());
    }

    public static boolean validateAnnounce(final Packet packet) {
        return validateAnnounce(packet, false);
    }

    public static boolean validateAnnounce(final Packet packet, final  boolean onlyValidateSignature) {
        if (packet.getPacketType() == ANNOUNCE) {
            var destinationHash = packet.getDestinationHash();
            var destinationHashString = Hex.encodeHexString(destinationHash);
            // Python announce: public_key(64) + name_hash(10) + random_hash(10) + [ratchet(32)] + signature(64)
            var publicKey = subarray(packet.getData(), 0, KEYSIZE / 8);
            var nameHash = subarray(packet.getData(), KEYSIZE / 8, KEYSIZE / 8 + NAME_HASH_LENGTH / 8);
            var randomHash = subarray(packet.getData(), KEYSIZE / 8 + NAME_HASH_LENGTH / 8, KEYSIZE / 8 + NAME_HASH_LENGTH / 8 + 10);
            byte[] ratchet = null;
            byte[] signature = null;
            byte[] appData = null;

            if (packet.getContextFlag() == FLAG_SET) {
                ratchet = subarray(packet.getData(), KEYSIZE / 8 + NAME_HASH_LENGTH / 8 + 10, KEYSIZE / 8 + NAME_HASH_LENGTH / 8 + 10 + RATCHETSIZE / 8);
                signature = subarray(packet.getData(), KEYSIZE / 8 + NAME_HASH_LENGTH / 8 + 10 + RATCHETSIZE / 8, KEYSIZE / 8 + NAME_HASH_LENGTH / 8 + 10 + RATCHETSIZE / 8 + SIGLENGTH / 8);

                if (packet.getData().length > KEYSIZE / 8 + NAME_HASH_LENGTH / 8 + 10 + RATCHETSIZE / 8 + SIGLENGTH / 8) {
                    appData = subarray(packet.getData(), KEYSIZE / 8 + NAME_HASH_LENGTH / 8 + 10 + RATCHETSIZE / 8 + SIGLENGTH / 8, packet.getData().length);
                }
            } else {
                signature = subarray(packet.getData(), KEYSIZE / 8 + NAME_HASH_LENGTH / 8 + 10, KEYSIZE / 8 + NAME_HASH_LENGTH / 8 + 10 + SIGLENGTH / 8);

                if (packet.getData().length > KEYSIZE / 8 + NAME_HASH_LENGTH / 8 + 10 + SIGLENGTH / 8) {
                    appData = subarray(packet.getData(), KEYSIZE / 8 + NAME_HASH_LENGTH / 8 + 10 + SIGLENGTH / 8, packet.getData().length);
                }
            }

            // ── Announce stamp (RNS 1.6.x) ───────────────────────────────────────
            // When present, the stamp ext payload is appended to app_data and is
            // covered by the announce signature. Parse and enforce it before
            // signature work, mirroring Identity.validate_announce ordering.
            byte[] storedAppData = appData;
            byte[] announceStamp = null;
            Double announceStampValue = null;
            Double announcedLrCost = null;
            boolean stamped = false;
            boolean stampValidated = false;

            if (STAMPS_ENABLED && nonNull(storedAppData) && storedAppData.length >= EXTPAYLOADLENGTH) {
                var extPayload = subarray(storedAppData, storedAppData.length - EXTPAYLOADLENGTH, storedAppData.length);
                int anchor = extPayload[extPayload.length - 1] & 0xFF;
                boolean extended = (anchor & 0x80) != 0;
                int lrCostInt = anchor & 0x7F;
                int lrCostFrac = extPayload[extPayload.length - 2] & 0xFF;
                double lrCost = Stamp.costFromBytes(new byte[]{(byte) lrCostInt, (byte) lrCostFrac});
                boolean knownFormat = !extended && lrCost <= STAMP_COST_CAP;

                if ((extPayload[0] & 0xFF) != EXTPAYLOADMARKER || !knownFormat) {
                    stamped = false;
                } else {
                    stamped = true;
                    try {
                        announceStamp = subarray(extPayload, EXTHEADERLENGTH, EXTHEADERLENGTH + STAMPLENGTH);
                        var material = concatArrays(destinationHash, publicKey, nameHash);
                        var workblock = Stamp.stampWorkblock(material, 0);
                        stampValidated = Stamp.stampValid(announceStamp, DESTINATION_COST, workblock);
                        announceStampValue = Stamp.stampValue(workblock, announceStamp);

                        if (stampValidated) {
                            storedAppData = storedAppData.length == EXTPAYLOADLENGTH
                                    ? null
                                    : subarray(storedAppData, 0, storedAppData.length - EXTPAYLOADLENGTH);
                            announcedLrCost = lrCost;
                        }
                    } catch (Exception e) {
                        log.error("Announce stamp parsing failed", e);
                        stampValidated = false;
                    }
                }
            }

            // NOTE: Java port has no per-interface destination_cost yet; use the
            // global DESTINATION_COST, matching the reference's default path.
            if (STAMPS_ENABLED && STAMPS_ENFORCED) {
                if (!stamped) {
                    log.debug("Received announce for {} without a stamp", destinationHashString);
                    return false;
                } else if (!stampValidated) {
                    log.debug("Received announce for {} with an invalid or insufficient stamp (value {})",
                            destinationHashString, announceStampValue);
                    return false;
                }
            }

            byte[] signedData = concatArrays(destinationHash, publicKey, nameHash, randomHash, requireNonNullElse(ratchet, new byte[0]), requireNonNullElse(appData, new byte[0]));

            var announcedIdentity = new Identity(false);
            announcedIdentity.loadPublicKey(publicKey);

            if (nonNull(announcedIdentity.getSigPub()) && announcedIdentity.validate(signature, signedData)) {
                if (onlyValidateSignature) {
                    return true;
                }

                var hashHaterial = concatArrays(nameHash, announcedIdentity.getHash());
                var expectedHash = subarray(fullHash(hashHaterial), 0, TRUNCATED_HASHLENGTH / 8);
                if (Arrays.equals(destinationHash, expectedHash)) {
                    // Check if we already have a public key for this destination
                    // and make sure the public key is not different.
                    if (KNOWN_DESTINATIONS.containsKey(destinationHashString)
                            && isFalse(Arrays.equals(publicKey, KNOWN_DESTINATIONS.get(destinationHashString).getPublicKey()))) {
                        // In reality, this should never occur, but in the odd case
                        // that someone manages a hash collision, we reject the announce.
                        log.error(
                                "Received announce with valid signature and destination hash, but announced public key does not match already known public key.\n" +
                                        "This may indicate an attempt to modify network paths, or a random hash collision. The announce was rejected."
                        );

                        return false;
                    }
                    remember(packet.getHash(), destinationHash, publicKey, storedAppData, ratchet,
                            announceStamp, nonNull(announceStampValue) ? announceStampValue : 0.0, announcedLrCost);

                    var signalStr = "";
                    if (nonNull(packet.getRssi()) || nonNull(packet.getSnr())) {
                        var stringBuilder = new StringBuilder(" [");
                        if (nonNull(packet.getRssi())) {
                            stringBuilder.append("RSSI ").append(packet.getRssi()).append("dBm");
                            if (nonNull(packet.getSnr())) {
                                stringBuilder.append(", ");
                            }
                        }
                        if (nonNull(packet.getSnr())) {
                            stringBuilder.append("SNR ").append(packet.getSnr()).append("dB");
                        }
                        stringBuilder.append("]");

                        signalStr = stringBuilder.toString();
                    }

                    if (nonNull(packet.getTransportId())){
                        log.trace("Valid announce for {} {} hops away, received via {} on {} {}",
                                destinationHashString, packet.getHops(), Hex.encodeHexString(packet.getTransportId()),
                                packet.getReceivingInterface(), signalStr);
                    } else {
                        log.trace("Valid announce for {} {} hops away, received on {} {}",
                                destinationHashString, packet.getHops(), packet.getReceivingInterface(), signalStr);
                    }

                    return true;
                } else {
                    log.debug("Received invalid announce for {}: Destination mismatch.", destinationHashString);

                    return false;
                }
            } else {
                log.debug("Received invalid announce for {}: Invalid signature.", destinationHashString);

                return false;
            }
        }

        return false;
    }

    public static void remember(@NonNull byte[] packetHash, @NonNull byte[] destinationHash, @NonNull byte[] publicKey, byte[] app_data) {
        remember(packetHash, destinationHash, publicKey, app_data, null, null, 0.0, null);
    }

    public static void remember(@NonNull byte[] packetHash, @NonNull byte[] destinationHash, @NonNull byte[] publicKey, byte[] app_data, byte[] ratchet) {
        remember(packetHash, destinationHash, publicKey, app_data, ratchet, null, 0.0, null);
    }

    public static void remember(@NonNull byte[] packetHash, @NonNull byte[] destinationHash, @NonNull byte[] publicKey,
                                byte[] app_data, byte[] ratchet, byte[] stamp, double stampValue, Double lrCost) {
        var key = Hex.encodeHexString(destinationHash);
        if (publicKey.length != KEYSIZE / 8) {
            throw new IllegalArgumentException(
                    String.format("Can't remember %s, the public key size of %s is not valid.", key, publicKey.length)
            );
        }

        KNOWN_DESTINATIONS.put(key, new DestinationData(key, System.currentTimeMillis(), packetHash, publicKey, app_data, stamp, stampValue, lrCost));
        if (ratchet != null) {
            Identity.rememberRatchet(destinationHash, ratchet);
        }
    }



    /**
     * Recall identity for a destination hash.
     *
     * @param destinationHash estination hash as <strong>byte[]</strong>.
     * @return An {@link Identity} instance that can be used to create an outgoing {@link Destination},
     * or null if the destination is unknown
     */
    public static Identity recall(@NonNull byte[] destinationHash) {
        var key = Hex.encodeHexString(destinationHash);
        if (KNOWN_DESTINATIONS.containsKey(key)) {
            var identityData = KNOWN_DESTINATIONS.get(key);
            var identity = new Identity(false);
            identity.loadPublicKey(identityData.getPublicKey());
            identity.setAppData(identityData.getAppData());

            return identity;
        } else {
            return Transport.getInstance().getDestinations().stream()
                    .filter(destination -> Arrays.equals(destinationHash, destination.getHash()))
                    .map(
                            destination -> {
                                var identity = new Identity(false);
                                identity.loadPublicKey(destination.getIdentity().getPublicKey());

                                return identity;
                            }
                    )
                    .findFirst()
                    .orElse(null);
        }
    }

    /**
     * Recall last heard app_data for a destination hash.
     *
     * @param destinationHash estination hash as <strong>byte[]</strong>.
     * @return <strong>byte[]</strong> containing app_data, or <strong>null</strong> if the destination is unknown.
     */
    public static byte[] recallAppData(@NonNull byte[] destinationHash) {
        var key = Hex.encodeHexString(destinationHash);

        return KNOWN_DESTINATIONS.containsKey(key) ? KNOWN_DESTINATIONS.get(key).getAppData() : null;
    }

    /**
     * Recall the link request cost announced by a destination.
     *
     * @param destinationHash destination hash as <strong>byte[]</strong>.
     * @return the announced link request cost, or {@code null} when the last announce carried no stamp
     * (and therefore no advertised link cost).
     */
    public static Double recallLinkCost(byte[] destinationHash) {
        var entry = KNOWN_DESTINATIONS.get(Hex.encodeHexString(destinationHash));

        return isNull(entry) ? null : entry.getLinkCost();
    }

    @Data
    @AllArgsConstructor
    @NoArgsConstructor
    public static final class DestinationData {

        private String destinationHash;
        private long timestamp;
        @JsonAlias("packet_hash")
        private byte[] packetHash;
        @JsonAlias("public_key")
        private byte[] publicKey;
        @JsonAlias("app_data")
        private byte[] appData;
        private byte[] stamp;
        @JsonAlias("stamp_value")
        private Double stampValue;
        @JsonAlias("link_cost")
        private Double linkCost;

        public DestinationData(String destinationHash, long timestamp, byte[] packetHash, byte[] publicKey, byte[] appData) {
            this(destinationHash, timestamp, packetHash, publicKey, appData, null, 0.0, null);
        }

        public byte[] getPackageHash() {
            return packetHash;
        }
        public byte[] getPublicKey() {
            return publicKey;
        }
        public byte[] getAppData() {
            return appData;
        }
        public byte[] getStamp() {
            return stamp;
        }
        public Double getStampValue() {
            return stampValue == null ? 0.0 : stampValue;
        }
        public Double getLinkCost() {
            return linkCost;
        }
        public void setDestinationHash(String destinationHash) {
            this.destinationHash = destinationHash;
        }
        public void setTimestamp(long timestamp) {
            this.timestamp = timestamp;
        }
        public void setPacketHash(byte[] packetHash) {
            this.packetHash = packetHash;
        }
        public void setPublicKey(byte[] publicKey) {
            this.publicKey = publicKey;
        }
        public void setAppData(byte[] appData) {
            this.appData = appData;
        }
        public void setStamp(byte[] stamp) {
            this.stamp = stamp;
        }
        public void setStampValue(Double stampValue) {
            this.stampValue = stampValue;
        }
        public void setLinkCost(Double linkCost) {
            this.linkCost = linkCost;
        }
    }
}
