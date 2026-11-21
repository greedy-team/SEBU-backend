package com.sebu.backend.news;

import okhttp3.Dns;
import okhttp3.OkHttpClient;

import java.net.Inet4Address;
import java.net.Proxy;
import java.net.UnknownHostException;
import java.time.Duration;

final class NewsSourceHttp {
    private NewsSourceHttp() {}

    static OkHttpClient createClient() {
        return new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .dns(host -> {
                    // Pass the same verified public addresses to the socket.
                    var addresses = Dns.SYSTEM.lookup(host).stream()
                            .filter(address -> address instanceof Inet4Address && isPublicIpv4(address.getAddress()))
                            .toList();
                    if (addresses.isEmpty()) throw new UnknownHostException("No permitted public address");
                    return addresses;
                })
                .followRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(Duration.ofSeconds(5))
                .callTimeout(Duration.ofSeconds(12))
                .build();
    }

    private static boolean isPublicIpv4(byte[] bytes) {
        int first = Byte.toUnsignedInt(bytes[0]);
        int second = Byte.toUnsignedInt(bytes[1]);
        return first > 0 && first < 224 && first != 10 && first != 127
                && !(first == 100 && second >= 64 && second <= 127)
                && !(first == 169 && second == 254) && !(first == 172 && second >= 16 && second <= 31)
                && !(first == 192 && (second == 0 || second == 168))
                && !(first == 198 && (second == 18 || second == 19 || second == 51))
                && !(first == 203 && second == 0);
    }
}
