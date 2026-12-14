package org.dynamisengine.barista.server;

import org.dynamisengine.barista.core.Coordinator;
import java.time.Duration;
import java.util.Map;

record Settings(int port, long maxImport, long diskReserve, int connections, Coordinator.Limits limits) {
    static Settings read(Map<String,String> env) {
        long mib = 1024L * 1024;
        long budget = number(env, "BARISTA_MEMORY_MIB", 16384, 1, 1048576) * mib;
        long headroom = number(env, "BARISTA_RESERVE_MIB", 512, 1, 1048576) * mib;
        return new Settings((int)number(env,"BARISTA_PORT",0,0,65535),
            number(env,"BARISTA_IMPORT_MIB",8192,1,1048576) * mib, number(env,"BARISTA_DISK_RESERVE_MIB",256,1,1048576) * mib,
            (int)number(env,"BARISTA_CONNECTIONS",32,2,256),
            new Coordinator.Limits((int)number(env,"BARISTA_QUEUE_COUNT",8,1,1024),
                number(env,"BARISTA_QUEUE_MIB",2,1,256) * mib, budget - headroom,
                Duration.ofSeconds(number(env,"BARISTA_QUEUE_SECONDS",30,1,3600)),
                Duration.ofSeconds(number(env,"BARISTA_RUN_SECONDS",120,1,3600)),
                Duration.ofSeconds(number(env,"BARISTA_IDLE_SECONDS",300,1,86400))));
    }
    private static long number(Map<String,String> env, String key, long fallback, long min, long max) {
        long n = Long.parseLong(env.getOrDefault(key, Long.toString(fallback)));
        if (n < min || n > max) throw new IllegalArgumentException("Invalid " + key);
        return n;
    }
}
