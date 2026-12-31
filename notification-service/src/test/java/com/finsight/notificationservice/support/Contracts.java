package com.finsight.notificationservice.support;

import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** Reads the /contracts folder, which the sender and the receivers of an event share. */
public final class Contracts {

    private Contracts() {
    }

    /**
     * The example that all services agreed on, with some values replaced. A field that is not
     * in the contract is an error: no service sends it.
     */
    public static String event(String name, Map<String, Object> values) {
        DocumentContext event = JsonPath.parse(read(name));
        values.forEach((field, value) -> {
            event.read("$." + field);
            event.set("$." + field, value);
        });
        return event.jsonString();
    }

    private static String read(String name) {
        try {
            return Files.readString(Path.of("../contracts", name + ".json"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
