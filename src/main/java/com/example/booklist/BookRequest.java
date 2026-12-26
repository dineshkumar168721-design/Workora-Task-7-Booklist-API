// BookRequest.java: validates the JSON sent by a client.
package com.example.booklist;

import java.time.Year;
import java.util.ArrayList;
import java.util.List;

public record BookRequest(String title, String author, Integer publishedYear, String genre) {
    public List<String> problems() {
        List<String> problems = new ArrayList<>();
        text(problems, "title", title, 200);
        text(problems, "author", author, 120);
        text(problems, "genre", genre, 60);
        if (publishedYear == null) {
            problems.add("publishedYear is required");
        } else if (publishedYear < 1 || publishedYear > Year.now().getValue()) {
            problems.add("publishedYear must be from 1 to " + Year.now().getValue());
        }
        return problems;
    }

    static void text(List<String> problems, String field, String value, int max) {
        if (value == null || value.isBlank()) {
            problems.add(field + " is required");
        } else if (value.strip().length() > max) {
            problems.add(field + " must be " + max + " characters or fewer");
        }
    }

    public Book toBook() {
        return new Book(title.strip(), author.strip(), publishedYear, genre.strip());
    }
}
