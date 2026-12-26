// LoadBooks.java: adds the 12 sample books in java_books_seed_v1.json to the running app, with one POST
// request for each. (Done.) Start the app first; then, in a second terminal in this folder:
//
//     java LoadBooks.java
//
// The app keeps its books in memory, so run this once after each start of the app: twice adds each book
// twice. BOOK_API_URL, when it is set, is the app's address in place of http://localhost:8080.

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class LoadBooks {
    static final String BASE = System.getenv().getOrDefault("BOOK_API_URL", "http://localhost:8080");
    static final String BOOKS = BASE + "/api/books";

    public static void main(String[] args) throws IOException, InterruptedException {
        List<String> books = objects(Files.readString(Path.of("java_books_seed_v1.json"), StandardCharsets.UTF_8));
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        int added = 0;
        for (String book : books) {
            HttpRequest post = HttpRequest.newBuilder(URI.create(BOOKS)).timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(book, StandardCharsets.UTF_8)).build();
            HttpResponse<String> answer;
            try {
                answer = client.send(post, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (ConnectException e) {
                System.out.println("Nothing answers at " + BASE + ". Start the app first, and wait for the line "
                        + "that says Started BooklistApplication.");
                return;
            }
            String title = field(book, "title");
            if (answer.statusCode() != 201) {
                System.out.println("Not added: " + title + ". POST " + BOOKS + " answered " + answer.statusCode()
                        + ": " + answer.body());
                System.out.println("Stopped. Fix that, restart the app, and run LoadBooks.java again.");
                return;
            }
            added++;
            System.out.printf("201 Created  id %-3s %s%n", field(answer.body(), "id"), title);
        }
        System.out.println("Added " + added + " of " + books.size() + " books.");
    }

    // The {...} objects of a JSON array of flat objects (no object inside another), each as its own text.
    static List<String> objects(String json) {
        List<String> objects = new ArrayList<>();
        int start = json.indexOf('{');
        while (start >= 0) {
            int end = json.indexOf('}', start);
            objects.add(json.substring(start, end + 1));
            start = json.indexOf('{', end);
        }
        return objects;
    }

    // One value of a flat JSON object, as text: enough for these files, not a full JSON reader.
    static String field(String json, String name) {
        Pattern pattern = Pattern.compile("\"" + name + "\"\\s*:\\s*(\"([^\"]*)\"|[-0-9.]+)");
        Matcher m = pattern.matcher(json);
        if (!m.find()) {
            return "?";
        }
        return m.group(2) != null ? m.group(2) : m.group(1);
    }
}
