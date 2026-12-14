package org.dynamisengine.barista.cli;

import org.dynamisengine.barista.client.BaristaClient;
import org.dynamisengine.barista.protocol.Wire;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import picocli.CommandLine;
import picocli.CommandLine.*;

@Command(name="barista", mixinStandardHelpOptions=true, version="Barista 0.1.0-SNAPSHOT",
    description="Use a local Barista service. Start it with barista serve.")
public final class Main implements Runnable {
    @Spec CommandLine.Model.CommandSpec spec;
    public void run() { spec.commandLine().usage(System.out); }
    BaristaClient client() throws IOException { return new BaristaClient(Wire.home()); }
    @Command(name="serve", description="Start the foreground service with the packaged launcher.")
    void serve() { throw new IllegalStateException("Use the bin/barista launcher to start the service"); }
    @Command(name="ps", description="Show resident model, memory and requests.")
    void ps() throws Exception { show(client().status()); }
    @Command(name="list", description="List installed aliases and revisions.")
    void list() throws Exception { show(client().models()); }
    @Command(name="import", description="Import a qualified local GGUF.")
    void install(@Parameters(index="0") Path file, @Option(names="--as", required=true) String alias) throws Exception {
        show(client().install(file, alias));
    }
    @Command(name="stop", description="Drain and unload a model.")
    void stop(@Parameters(index="0") String alias) throws Exception { show(client().stop(alias)); }
    @Command(name="rm", description="Remove an installed alias.")
    void remove(@Parameters(index="0") String alias, @Option(names="--yes") boolean yes) throws Exception {
        if (!yes && (System.console() == null || !"yes".equals(System.console().readLine("Remove %s? Type yes: ", alias))))
            throw new IllegalArgumentException("Removal requires confirmation or --yes");
        show(client().remove(alias));
    }
    @Command(name="cancel", description="Cancel a queued or active request.")
    void cancel(@Parameters(index="0") UUID id) throws Exception { show(client().cancel(id)); }
    @Command(name="run", description="Chat interactively, pipe one chat turn, or use --raw for text.")
    void generate(@Parameters(index="0") String model, @Option(names="--raw") boolean raw, @Option(names="--json") boolean json,
            @Option(names="--stream") boolean stream, @Option(names="--seed", defaultValue="401") long seed,
            @Option(names="--max-tokens", defaultValue="32") int max) throws Exception {
        if (stream && json) throw new IllegalArgumentException("Choose --stream or --json");
        var client = client();
        var history = new ArrayList<Map<String,String>>();
        var console = System.console();
        boolean interactive = !raw && console != null;
        do {
            String prompt = interactive ? console.readLine("> ") : new String(Wire.bounded(System.in, Wire.REQUEST_LIMIT), StandardCharsets.UTF_8);
            if (prompt == null) return;
            var payload = new LinkedHashMap<String,Object>();
            boolean live = !json && (stream || !raw);
            payload.put("model", model); payload.put("seed", seed); payload.put("max_tokens", max); payload.put("stream", live);
            if (raw) payload.put("prompt", prompt);
            else { history.add(Map.of("role","user","content",prompt)); payload.put("messages",history); }
            UUID id = UUID.randomUUID();
            Thread hook = Thread.ofPlatform().unstarted(() -> {
                try { client.cancel(id); } catch (Exception ignored) {}
            });
            Runtime.getRuntime().addShutdownHook(hook);
            var output = new StringBuilder();
            try {
                var result = client.generate(id, payload, !raw, delta -> { output.append(delta); System.out.print(delta); System.out.flush(); });
                if (!live) {
                    var choice = result.path("choices").path(0);
                    output.append(raw ? choice.path("text").asText() : choice.path("message").path("content").asText());
                }
                if (json) show(result);
                else if (live) System.out.println();
                else System.out.println(output);
                if (!raw) history.add(Map.of("role","assistant","content",output.toString()));
            } finally { Runtime.getRuntime().removeShutdownHook(hook); }
        } while (interactive);
    }
    private static void show(Object data) throws IOException {
        System.out.println(Wire.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(data));
    }
    public static void main(String[] args) {
        var cli = new CommandLine(new Main());
        cli.setExecutionExceptionHandler((e, cmd, parsed) -> {
            System.err.println(e.getMessage());
            return e instanceof BaristaClient.Failure f ? f.exit : e instanceof InterruptedException ? 130 :
                e instanceof IllegalArgumentException ? 2 : 5;
        });
        System.exit(cli.execute(args));
    }
}
