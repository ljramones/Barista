package org.dynamisengine.barista.store;

import org.dynamisengine.barista.core.Engine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class CatalogCrashTest {
    @TempDir Path tmp;
    static final Engine inspectOnly = new Engine() {
        public String build() { return "fixture"; }
        public Set<String> capabilities() { return Set.of(); }
        public Profile inspect(Path file,String digest) { return new Profile(digest,"fixture",1); }
        public Loaded open(Path file,Profile profile) { throw new AssertionError(); }
    };
    @Test void abruptProcessExitBeforeAndAfterPublicationRecoversCompleteRevision() throws Exception {
        Path dir=tmp.resolve("private");
        try (var store=new Catalog(dir,1024,0,TestAdmission.INSTANCE)) {
            store.install("model",new ByteArrayInputStream("old".getBytes()),null,inspectOnly);
        }
        for(String stage : new String[]{"staging","published"}) {
            var child=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-cp",System.getProperty("java.class.path"),getClass().getName(),dir.toString(),stage).inheritIO().start();
            try {
                assertTrue(child.waitFor(10,TimeUnit.SECONDS));
                assertEquals(0,child.exitValue());
            } finally { if(child.isAlive()) child.destroyForcibly(); }
            try (var recovered=new Catalog(dir,1024,0,TestAdmission.INSTANCE);var pin=recovered.pin("model")) {
                assertEquals(stage.equals("staging")?"old":"replacement",Files.readString(pin.path()));
                try(var staged=Files.list(dir.resolve("staging"))) { assertEquals(0,staged.count()); }
            }
        }
    }
    public static void main(String[] args) throws Exception {
        try (var store=new Catalog(Path.of(args[0]),1024,0,TestAdmission.INSTANCE)) {
            var bytes=new ByteArrayInputStream("replacement".getBytes()) {
                @Override public int read(byte[] dest,int offset,int length) {
                    int count=super.read(dest,offset,length);
                    if(count < 0 && args[1].equals("staging")) Runtime.getRuntime().halt(0);
                    return count;
                }
            };
            store.install("model",bytes,null,inspectOnly);
            if(args[1].equals("published")) Runtime.getRuntime().halt(0);
            throw new AssertionError("Unreached crash point");
        }
    }
}
