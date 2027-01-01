package com.finsight.transactionservice.support;

import org.json.JSONException;
import org.skyscreamer.jsonassert.Customization;
import org.skyscreamer.jsonassert.JSONAssert;
import org.skyscreamer.jsonassert.JSONCompareMode;
import org.skyscreamer.jsonassert.comparator.CustomComparator;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Reads the /contracts folder, which the sender and the receivers of an event share. */
public final class Contracts {

    private Contracts() {
    }

    /**
     * A service may add fields to its event, but must not remove or change one that is in the
     * contract. Generated values, such as IDs, only need the same format.
     */
    public static void assertRespected(String name, String event, String... generatedFields)
            throws JSONException {
        Customization[] sameFormat = Arrays.stream(generatedFields)
                .map(field -> new Customization(field,
                        (actual, expected) -> format(actual).equals(format(expected))))
                .toArray(Customization[]::new);
        JSONAssert.assertEquals(read(name), event,
                new CustomComparator(JSONCompareMode.LENIENT, sameFormat));
    }

    private static String format(Object value) {
        String text = value.toString();
        if (text.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
            return "uuid";
        }
        return text.matches("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d(:\\d\\d(\\.\\d+)?)?") ? "date-time" : text;
    }

    private static String read(String name) {
        try {
            return Files.readString(Path.of("../contracts", name + ".json"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
