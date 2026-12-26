package org.dynamisengine.barista.store;

import org.dynamisengine.barista.core.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CatalogTest {
    @TempDir Path tmp;
    final Engine inspector = new Engine() {
        public String build() { return "test"; }
        public Set<String> capabilities(){return Set.of();}
        public Profile inspect(Path file,String digest) throws IOException {
            if(Files.size(file)==0) throw Problem.invalid("Empty file");
            return new Profile(digest,"test",100);
        }
        public Loaded open(Path file,Profile profile){throw new AssertionError();}
    };
    Models.Revision put(Catalog c,String value) throws Exception {
        return c.install("alias",new ByteArrayInputStream(value.getBytes()),null,inspector);
    }
    @Test void atomicReplacementAndDeferredReclamation() throws Exception {
        try(var store=new Catalog(tmp.resolve("data"),100,0,TestAdmission.INSTANCE)) {
            var old=put(store,"one");
            var held=store.pin("alias");
            var newer=put(store,"two");
            assertTrue(newer.version()>old.version());
            assertEquals("one",Files.readString(held.path()));
            assertTrue(Files.exists(held.path()));
            store.remove("alias");
            assertTrue(store.list().isEmpty());
            held.close(); held.close();
            assertFalse(Files.exists(held.path()));
        }
    }
    @Test void interruptedImportAndDiskLimitLeaveCatalogIntact() throws Exception {
        Path dir=tmp.resolve("data");
        try(var store=new Catalog(dir,100,0,TestAdmission.INSTANCE)) {
            var old=put(store,"old");
            InputStream broken=new InputStream() { public int read() throws IOException { throw new IOException("Interrupted upload"); } };
            assertThrows(IOException.class,()->store.install("alias",broken,null,inspector));
            assertThrows(Problem.class,()->put(store,""));
            assertThrows(Problem.class,()->put(store,"x".repeat(101)));
            assertThrows(Problem.class,()->store.install("alias",new ByteArrayInputStream(new byte[]{1}),"0".repeat(64),inspector));
            assertThrows(Problem.class,()->store.pin("../outside"));
            assertEquals(List.of(old),store.list());
            assertThrows(java.nio.channels.OverlappingFileLockException.class,()->new Catalog(dir,100,0,TestAdmission.INSTANCE));
        }
        Files.writeString(dir.resolve("staging/upload-abandoned.part"),"partial");
        Files.writeString(dir.resolve("objects/unreferenced"),"keep for review");
        try(var reopened=new Catalog(dir,100,100,()->100L,TestAdmission.INSTANCE)) {
            assertThrows(Problem.class,()->put(reopened,"new"));
            assertFalse(Files.exists(dir.resolve("staging/upload-abandoned.part")));
            assertEquals(List.of("unreferenced"),reopened.recoveredOrphans());
            assertTrue(Files.exists(dir.resolve("objects/unreferenced")));
            try(var pin=reopened.pin("alias")) { assertEquals("old",Files.readString(pin.path())); }
        }
    }
    @Test void startupRejectsCorruptedReferencedBytes() throws Exception {
        Path dir=tmp.resolve("data");
        try(var store=new Catalog(dir,100,0,TestAdmission.INSTANCE)) {
            put(store,"old");
            try(var pin=store.pin("alias")) { Files.writeString(pin.path(),"bad"); }
        }
        assertThrows(IOException.class,()->new Catalog(dir,100,0,TestAdmission.INSTANCE));
    }
}
