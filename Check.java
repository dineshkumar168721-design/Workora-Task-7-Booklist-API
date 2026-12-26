// Check.java: checks your API the way a reviewer would, by sending it requests.
//
// Start the app first, in a terminal in this folder, and wait for the line with Started BooklistApplication:
//
//     .\mvnw.cmd spring-boot:run       on Windows
//     ./mvnw spring-boot:run           on macOS and Linux
//
// Then open a second terminal in this folder, and run:
//
//     java Check.java
//
// Each line says PASS or FAIL, and a FAIL line says what came back instead. The checks talk to the app that
// is running: after a change, stop the app with Ctrl+C and start it again, then run the checks. They delete
// the books they add, once DELETE works. They send their requests to http://localhost:8080, or to the address
// in BOOK_API_URL when it is set. You do not need to change this file.

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Scanner;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Year;
import java.util.LinkedHashMap;
import java.util.Random;

public class Check {
    static final int SECONDS = 10;                  // the most time one check may take
    static int passed = 0;
    static int failed = 0;
    static final List<Path> temporary = new ArrayList<>();

    // ---------------------------------------------------------------- what a check can report
    static class Failed extends RuntimeException {
        Failed(String message) {
            super(message);
        }
    }

    interface Body {
        void run() throws Exception;
    }

    static void expect(boolean ok, String message) {
        if (!ok) throw new Failed(message);
    }

    // expectSame(what, expected, actual): a FAIL line that shows both values
    static void expectSame(String what, Object expected, Object actual) {
        boolean same = expected == null ? actual == null
                : expected instanceof Double && actual instanceof Double
                        ? Math.abs((Double) expected - (Double) actual) < 1e-9
                        : expected.equals(actual);
        if (!same) throw new Failed(what + " gave " + show(actual) + ", expected " + show(expected));
    }

    // expectThrows(what, kind, body): body must throw kind (or a subclass); gives back what it threw
    static <T extends Throwable> T expectThrows(String what, Class<T> kind, Body body) throws Exception {
        try {
            body.run();
        } catch (Throwable thrown) {
            if (isTodo(thrown)) throw (RuntimeException) thrown;
            if (kind.isInstance(thrown)) return kind.cast(thrown);
            throw new Failed(what + " threw " + thrown.getClass().getSimpleName() + " (" + thrown.getMessage()
                    + "), expected " + kind.getSimpleName());
        }
        throw new Failed(what + " threw nothing, expected " + kind.getSimpleName());
    }

    // ---------------------------------------------------------------- how values look in a FAIL line
    static String show(Object value) {
        if (value == null) return "null";
        if (value instanceof String) {
            String text = (String) value;
            if (text.length() > 300) text = text.substring(0, 300) + " (and more)";
            return "\"" + text.replace("\n", "\\n").replace("\t", "\\t").replace("\"", "\\\"") + "\"";
        }
        if (value instanceof Character) return "'" + value + "'";
        if (value instanceof Collection) {
            List<String> parts = new ArrayList<>();
            for (Object item : (Collection<?>) value) parts.add(show(item));
            return "[" + String.join(", ", parts) + "]";
        }
        if (value instanceof Map) {
            List<String> parts = new ArrayList<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
                parts.add(show(e.getKey()) + "=" + show(e.getValue()));
            }
            return "{" + String.join(", ", parts) + "}";
        }
        return String.valueOf(value);
    }

    // ---------------------------------------------------------------- typing in and reading what is printed
    // typing("85", "92"): a Scanner that reads those lines, as if a person typed them and pressed Enter
    static Scanner typing(String... lines) {
        StringBuilder text = new StringBuilder();
        for (String line : lines) text.append(line).append('\n');
        return new Scanner(text.toString());
    }

    // A screen to print on: pass screen.out where your method takes a PrintStream, then read screen.text()
    static final class Screen {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);

        String text() {
            return bytes.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }

    // A temporary file with these lines (deleted at the end), for checks that read or save files
    static Path tempFile(String suffix, String... lines) throws Exception {
        Path file = Files.createTempFile("check-temp-", suffix);
        Files.write(file, List.of(lines), StandardCharsets.UTF_8);
        temporary.add(file);
        return file;
    }

    static Path tempPath(String suffix) throws Exception {
        Path file = tempFile(suffix);
        Files.delete(file);
        return file;
    }

    // ---------------------------------------------------------------- running one check
    static boolean isTodo(Throwable thrown) {
        return thrown instanceof UnsupportedOperationException && thrown.getMessage() != null
                && thrown.getMessage().startsWith("TODO ");
    }

    static String where(Throwable thrown) {
        for (StackTraceElement frame : thrown.getStackTrace()) {
            String file = frame.getFileName();
            if (file != null && !file.equals("Check.java") && frame.getClassName().indexOf('.') < 0
                    && frame.getLineNumber() > 0) {
                return " at " + file + ":" + frame.getLineNumber();
            }
        }
        return "";
    }

    static String explain(Throwable thrown) {
        if (thrown instanceof Failed) return thrown.getMessage();
        if (isTodo(thrown)) return "not written yet: " + thrown.getMessage();
        if (thrown instanceof NoSuchElementException && String.valueOf(thrown.getMessage()).contains("No line")
                || thrown instanceof NoSuchElementException && thrown.getMessage() == null) {
            return "kept reading after the typed lines ran out" + where(thrown)
                    + ": does it ask again forever, or read one line too many?";
        }
        String message = thrown.getMessage() == null ? "" : ": " + thrown.getMessage();
        return "threw " + thrown.getClass().getSimpleName() + message + where(thrown);
    }

    static final ExecutorService worker = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task);
        thread.setDaemon(true);
        return thread;
    });

    static void check(String name, Body body) {
        Future<?> running = worker.submit(() -> {
            body.run();
            return null;
        });
        String problem = null;
        try {
            running.get(SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            running.cancel(true);
            problem = "took more than " + SECONDS + " seconds: is there a loop that never ends?";
        } catch (ExecutionException e) {
            problem = explain(e.getCause());
        } catch (InterruptedException e) {
            problem = "was stopped";
        }
        if (problem == null) {
            passed++;
            System.out.println("  PASS  " + name);
        } else {
            failed++;
            System.out.println("  FAIL  " + name);
            for (String line : problem.split("\n")) System.out.println("        " + line);
        }
    }

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.US);              // 2.50, not 2,50, whatever the computer's language
        System.out.println("Checking Booklist API");
        System.out.println();
        all();
        System.out.println();
        System.out.println(passed + " of " + (passed + failed) + " checks passed.");
        for (Path file : temporary) Files.deleteIfExists(file);
        System.exit(0);
    }

    static void all() throws Exception {
        // A small JSON reader for the answers: an object becomes a Map, an array a List, a number a Long or a Double.
        // at[0] is where it has got to in the text.
        class Json {
            static Object parse(String text) {
                int[] at = {0};
                Object value = value(text, at);
                space(text, at);
                if (at[0] != text.length()) {
                    throw new IllegalArgumentException("more after the end of the JSON");
                }
                return value;
            }

            static void space(String text, int[] at) {
                while (at[0] < text.length() && Character.isWhitespace(text.charAt(at[0]))) {
                    at[0]++;
                }
            }

            static char next(String text, int[] at) {
                if (at[0] >= text.length()) {
                    throw new IllegalArgumentException("the JSON ends too early");
                }
                return text.charAt(at[0]++);
            }

            static Object value(String text, int[] at) {
                space(text, at);
                char c = next(text, at);
                at[0]--;
                if (c == '{') {
                    return object(text, at);
                }
                if (c == '[') {
                    return array(text, at);
                }
                if (c == '"') {
                    return string(text, at);
                }
                for (String word : List.of("true", "false", "null")) {
                    if (text.startsWith(word, at[0])) {
                        at[0] += word.length();
                        return word.equals("null") ? null : Boolean.valueOf(word);
                    }
                }
                int start = at[0];
                while (at[0] < text.length() && "+-0123456789.eE".indexOf(text.charAt(at[0])) >= 0) {
                    at[0]++;
                }
                String number = text.substring(start, at[0]);
                if (number.isEmpty()) {
                    throw new IllegalArgumentException("not JSON at character " + start);
                }
                return number.matches("-?[0-9]+") ? (Object) Long.valueOf(number) : (Object) Double.valueOf(number);
            }

            static Map<String, Object> object(String text, int[] at) {
                Map<String, Object> map = new LinkedHashMap<>();
                next(text, at);
                space(text, at);
                if (text.startsWith("}", at[0])) {
                    at[0]++;
                    return map;
                }
                while (true) {
                    space(text, at);
                    String key = string(text, at);
                    space(text, at);
                    if (next(text, at) != ':') {
                        throw new IllegalArgumentException("expected : at character " + (at[0] - 1));
                    }
                    map.put(key, value(text, at));
                    space(text, at);
                    char c = next(text, at);
                    if (c == '}') {
                        return map;
                    }
                    if (c != ',') {
                        throw new IllegalArgumentException("expected , or } at character " + (at[0] - 1));
                    }
                }
            }

            static List<Object> array(String text, int[] at) {
                List<Object> list = new ArrayList<>();
                next(text, at);
                space(text, at);
                if (text.startsWith("]", at[0])) {
                    at[0]++;
                    return list;
                }
                while (true) {
                    list.add(value(text, at));
                    space(text, at);
                    char c = next(text, at);
                    if (c == ']') {
                        return list;
                    }
                    if (c != ',') {
                        throw new IllegalArgumentException("expected , or ] at character " + (at[0] - 1));
                    }
                }
            }

            static String string(String text, int[] at) {
                if (next(text, at) != '"') {
                    throw new IllegalArgumentException("expected a string at character " + (at[0] - 1));
                }
                StringBuilder out = new StringBuilder();
                while (true) {
                    char c = next(text, at);
                    if (c == '"') {
                        return out.toString();
                    }
                    if (c != '\\') {
                        out.append(c);
                        continue;
                    }
                    char e = next(text, at);
                    switch (e) {
                        case 'n' -> out.append('\n');
                        case 't' -> out.append('\t');
                        case 'r' -> out.append('\r');
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'u' -> {
                            out.append((char) Integer.parseInt(text.substring(at[0], at[0] + 4), 16));
                            at[0] += 4;
                        }
                        default -> out.append(e);
                    }
                }
            }
        }

        // Requests to the running app, and what its answers must be.
        class Api {
            static final String BASE = System.getenv().getOrDefault("BOOK_API_URL", "http://localhost:8080");
            static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            static final String TOKEN = token();

            // Letters no real author has, so the books the checks add are easy to tell apart
            static String token() {
                Random random = new Random();
                StringBuilder text = new StringBuilder("Zq");
                for (int i = 0; i < 6; i++) {
                    text.append((char) ('a' + random.nextInt(26)));
                }
                return text.toString();
            }

            static HttpResponse<String> send(String method, String path, String json) throws Exception {
                HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(BASE + "/api/books" + path))
                        .timeout(Duration.ofSeconds(5));
                if (json == null) {
                    request.method(method, HttpRequest.BodyPublishers.noBody());
                } else {
                    request.header("Content-Type", "application/json")
                            .method(method, HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
                }
                try {
                    return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                } catch (ConnectException | HttpConnectTimeoutException e) {
                    throw new Failed("nothing answers at " + BASE + ". Start the app first in another terminal, wait for "
                            + "the line that says Started BooklistApplication, then run the checks again");
                } catch (IOException e) {
                    throw new Failed(method + " /api/books" + path + " got no answer: " + e);
                }
            }

            static String book(String title, String author, int year, String genre) {
                return "{\"title\": \"" + title + "\", \"author\": \"" + author + "\", \"publishedYear\": " + year
                        + ", \"genre\": \"" + genre + "\"}";
            }

            static String reason(int status) {
                return switch (status) {
                    case 200 -> "OK";
                    case 201 -> "Created";
                    case 204 -> "No Content";
                    case 400 -> "Bad Request";
                    case 404 -> "Not Found";
                    case 405 -> "Method Not Allowed";
                    case 415 -> "Unsupported Media Type";
                    case 500 -> "Internal Server Error";
                    case 501 -> "Not Implemented";
                    default -> "";
                };
            }

            // The answer must have this status code. 501 means a TODO line answered: its TODO is named.
            static void status(String what, int expected, HttpResponse<String> answer) {
                int got = answer.statusCode();
                if (got == expected) {
                    return;
                }
                if (got == 501 && answer.body().contains("TODO")) {
                    Object todo = ((Map<?, ?>) Json.parse(answer.body())).get("todo");
                    throw new UnsupportedOperationException(String.valueOf(todo));
                }
                String body = answer.body().length() > 200 ? answer.body().substring(0, 200) + " (and more)" : answer.body();
                String hint = got == 500 ? ". The app's terminal shows the exception, and the line it came from" : "";
                throw new Failed(what + " answered " + got + " " + reason(got) + ", expected " + expected + " "
                        + reason(expected) + (body.isBlank() ? "" : ": " + body) + hint);
            }

            // The answer's body, read as JSON.
            static Object json(String what, HttpResponse<String> answer) {
                try {
                    return Json.parse(answer.body());
                } catch (RuntimeException e) {
                    throw new Failed(what + " did not answer with JSON: " + show(answer.body()));
                }
            }

            @SuppressWarnings("unchecked")
            static Map<String, Object> object(String what, HttpResponse<String> answer) {
                Object value = json(what, answer);
                expect(value instanceof Map, what + " answered " + show(answer.body()) + ", expected a JSON object");
                return (Map<String, Object>) value;
            }

            @SuppressWarnings("unchecked")
            static List<Object> list(String what, HttpResponse<String> answer) {
                Object value = json(what, answer);
                expect(value instanceof List, what + " answered " + show(answer.body()) + ", expected a JSON array");
                return (List<Object>) value;
            }

            // POST a book that must be added; gives back its id
            static long add(String title, String author, int year, String genre) throws Exception {
                HttpResponse<String> answer = send("POST", "", book(title, author, year, genre));
                status("POST /api/books", 201, answer);
                Object id = object("POST /api/books", answer).get("id");
                expect(id instanceof Long, "POST /api/books answered " + show(answer.body()) + ": expected the new id");
                return (Long) id;
            }

            // Deletes what a check added, when DELETE works; nothing happens when it does not
            static void tidy(long id) {
                try {
                    send("DELETE", "/" + id, null);
                } catch (Exception e) {
                    // the app stops keeping it anyway when it stops
                }
            }

            // The messages in a 400 answer's errors list
            static List<String> errors(String what, HttpResponse<String> answer) {
                status(what, 400, answer);
                Object errors = object(what, answer).get("errors");
                expect(errors instanceof List && !((List<?>) errors).isEmpty(),
                        what + " answered " + show(answer.body()) + ": expected {\"errors\": [ the problems ]}");
                List<String> messages = new ArrayList<>();
                for (Object message : (List<?>) errors) {
                    messages.add(String.valueOf(message));
                }
                return messages;
            }

            static void mentions(String what, List<String> errors, String field) {
                boolean found = false;
                for (String message : errors) {
                    found |= message.contains(field);
                }
                expect(found, what + " gave the errors " + show(errors) + ": expected a message about " + field);
            }
        }

        check("The app answers at /api/books: Spring found BookController (done for you)", () -> {
            HttpResponse<String> answer = Api.send("GET", "", null);
            expect(answer.statusCode() != 404, "GET /api/books answered 404 Not Found. Is the package com.example.booklist, "
                    + "with BookController.java in src/main/java/com/example/booklist? Spring finds only the classes in "
                    + "the package of BooklistApplication, and in the packages inside it");
        });

        check("GET /api/books gives back every book, as a JSON array (TODO 1)", () -> {
            HttpResponse<String> answer = Api.send("GET", "", null);
            Api.status("GET /api/books", 200, answer);
            for (Object item : Api.list("GET /api/books", answer)) {
                expect(item instanceof Map && ((Map<?, ?>) item).keySet().containsAll(
                        List.of("id", "title", "author", "publishedYear", "genre")),
                        "each book needs id, title, author, publishedYear and genre; one was " + show(item));
            }
        });

        check("POST /api/books adds a book: 201 Created, its new id and its address (TODO 4)", () -> {
            String title = "Check Book " + Api.TOKEN;
            HttpResponse<String> answer = Api.send("POST", "", Api.book(title, "Asha Rao", 2001, "Novel"));
            Api.status("POST /api/books", 201, answer);
            Map<String, Object> book = Api.object("POST /api/books", answer);
            expect(book.get("id") instanceof Long, "the answer " + show(answer.body()) + " has no id");
            try {
                expectSame("the title in the answer", title, book.get("title"));
                expectSame("the year in the answer", 2001L, book.get("publishedYear"));
                String location = answer.headers().firstValue("Location").orElse("");
                expect(location.endsWith("/api/books/" + book.get("id")), "the Location header was " + show(location)
                        + ", expected the new book's address, /api/books/" + book.get("id"));
            } finally {
                Api.tidy((Long) book.get("id"));
            }
        });

        check("GET /api/books/{id} gives back that book, or 404 Not Found (TODO 2)", () -> {
            Api.status("GET /api/books/987654321, a book that is not there", 404, Api.send("GET", "/987654321", null));
            long id = Api.add("Check Book " + Api.TOKEN, "Asha Rao", 2001, "Novel");
            try {
                HttpResponse<String> answer = Api.send("GET", "/" + id, null);
                Api.status("GET /api/books/" + id, 200, answer);
                Map<String, Object> book = Api.object("GET /api/books/" + id, answer);
                expectSame("its id", id, book.get("id"));
                expectSame("its author", "Asha Rao", book.get("author"));
            } finally {
                Api.tidy(id);
            }
        });

        check("POST turns down a wrong book: 400 Bad Request, with the reasons (TODOs 3 and 4)", () -> {
            int later = Year.now().getValue() + 1;
            String[][] cases = {
                {"{\"author\": \"Asha Rao\", \"publishedYear\": 2001, \"genre\": \"Novel\"}", "title"},
                {Api.book("Check Book " + Api.TOKEN, "   ", 2001, "Novel"), "author"},
                {Api.book("Check Book " + Api.TOKEN, "Asha Rao", later, "Novel"), "publishedYear"},
                {"{\"title\": \"Check Book\", \"author\": \"Asha Rao\", \"genre\": \"Novel\"}", "publishedYear"},
                {Api.book("x".repeat(201), "Asha Rao", 2001, "Novel"), "title"},
            };
            for (String[] c : cases) {
                String what = "POST /api/books with " + c[0];
                Api.mentions(what, Api.errors(what, Api.send("POST", "", c[0])), c[1]);
            }
        });

        check("PUT /api/books/{id} changes a book, or gives 404 Not Found (TODO 5)", () -> {
            String body = Api.book("Check Book " + Api.TOKEN, "Asha Rao", 2001, "Novel");
            Api.status("PUT /api/books/987654321, a book that is not there", 404, Api.send("PUT", "/987654321", body));
            long id = Api.add("Check Book " + Api.TOKEN, "Asha Rao", 2001, "Novel");
            try {
                String changed = Api.book("Check Book " + Api.TOKEN + " 2", "Asha Rao", 2003, "Short stories");
                HttpResponse<String> answer = Api.send("PUT", "/" + id, changed);
                Api.status("PUT /api/books/" + id, 200, answer);
                expectSame("the genre in the answer", "Short stories", Api.object("PUT", answer).get("genre"));
                Map<String, Object> book = Api.object("GET after the PUT", Api.send("GET", "/" + id, null));
                expectSame("its id after the PUT", id, book.get("id"));
                expectSame("its year after the PUT", 2003L, book.get("publishedYear"));
            } finally {
                Api.tidy(id);
            }
        });

        check("PUT turns down a wrong book as POST does, and the book stays as it was (TODO 5)", () -> {
            long id = Api.add("Check Book " + Api.TOKEN, "Asha Rao", 2001, "Novel");
            try {
                String what = "PUT /api/books/" + id + " with an empty title";
                Api.mentions(what, Api.errors(what, Api.send("PUT", "/" + id, Api.book("", "Asha Rao", 2001, "Novel"))),
                        "title");
                Map<String, Object> book = Api.object("GET after the PUT", Api.send("GET", "/" + id, null));
                expectSame("its title after the PUT was turned down", "Check Book " + Api.TOKEN, book.get("title"));
            } finally {
                Api.tidy(id);
            }
        });

        check("DELETE /api/books/{id} takes a book out: 204 No Content, then 404 (TODO 6)", () -> {
            Api.status("DELETE /api/books/987654321, a book that is not there", 404,
                    Api.send("DELETE", "/987654321", null));
            long id = Api.add("Check Book " + Api.TOKEN, "Asha Rao", 2001, "Novel");
            Api.status("DELETE /api/books/" + id, 204, Api.send("DELETE", "/" + id, null));
            Api.status("GET /api/books/" + id + " after the DELETE", 404, Api.send("GET", "/" + id, null));
            Api.status("DELETE /api/books/" + id + " again", 404, Api.send("DELETE", "/" + id, null));
        });

        check("GET /api/books?author=rao: books by part of the author's name, any case (TODO 7)", () -> {
            long first = Api.add("Check Book " + Api.TOKEN + " A", "Meher " + Api.TOKEN, 1999, "Novel");
            long second = Api.add("Check Book " + Api.TOKEN + " B", "Kavi " + Api.TOKEN.toUpperCase(), 2005, "Poetry");
            long other = Api.add("Check Book " + Api.TOKEN + " C", "Asha Rao", 2001, "Novel");
            try {
                String query = "?author=" + Api.TOKEN.toLowerCase();
                HttpResponse<String> answer = Api.send("GET", query, null);
                Api.status("GET /api/books" + query, 200, answer);
                List<Object> ids = new ArrayList<>();
                for (Object item : Api.list("GET /api/books" + query, answer)) {
                    ids.add(((Map<?, ?>) item).get("id"));
                }
                expectSame("the ids of the books GET /api/books" + query + " found", List.of(first, second), ids);
            } finally {
                Api.tidy(first);
                Api.tidy(second);
                Api.tidy(other);
            }
        });

        check("The 12 sample books are there: java LoadBooks.java adds them (TODOs 1 and 4)", () -> {
            Path sample = Path.of("java_books_seed_v1.json");
            expect(Files.exists(sample), "java_books_seed_v1.json is not in this folder: copy it back from the kit");
            List<String> titles = new ArrayList<>();
            for (Object item : (List<?>) Json.parse(Files.readString(sample, StandardCharsets.UTF_8))) {
                titles.add(String.valueOf(((Map<?, ?>) item).get("title")));
            }
            HttpResponse<String> answer = Api.send("GET", "", null);
            Api.status("GET /api/books", 200, answer);
            List<String> there = new ArrayList<>();
            for (Object item : Api.list("GET /api/books", answer)) {
                there.add(String.valueOf(((Map<?, ?>) item).get("title")));
            }
            List<String> missing = new ArrayList<>(titles);
            missing.removeAll(there);
            if (!missing.isEmpty()) {
                throw new Failed(missing.size() + " of the 12 sample books are not there, such as " + show(missing.get(0))
                        + ": run java LoadBooks.java once the app is running, then the checks again");
            }
        });
    }
}
