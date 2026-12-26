// BookController.java: REST endpoints for the Booklist API.
package com.example.booklist;

import java.net.URI;
import java.util.List;
import java.util.Map;

import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/books")
public class BookController {
    static final Sort BY_ID = Sort.by("id");
    private final BookRepository books;

    public BookController(BookRepository books) { this.books = books; }

    @GetMapping
    public List<Book> all(@RequestParam(name = "author", required = false) String author) {
        if (author != null && !author.isBlank()) {
            return books.findByAuthorContainingIgnoreCase(author.strip(), BY_ID);
        }
        return books.findAll(BY_ID);
    }

    @GetMapping("/{id}")
    public ResponseEntity<Book> one(@PathVariable("id") Long id) {
        return books.findById(id).map(ResponseEntity::ok).orElse(ResponseEntity.notFound().build());
    }

    @PostMapping
    public ResponseEntity<?> add(@RequestBody BookRequest request) {
        List<String> problems = request.problems();
        if (!problems.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("errors", problems));
        }
        Book saved = books.save(request.toBook());
        return ResponseEntity.created(URI.create("/api/books/" + saved.getId())).body(saved);
    }

    @PutMapping("/{id}")
    public ResponseEntity<?> update(@PathVariable("id") Long id, @RequestBody BookRequest request) {
        var found = books.findById(id);
        if (found.isEmpty()) return ResponseEntity.notFound().build();
        List<String> problems = request.problems();
        if (!problems.isEmpty()) return ResponseEntity.badRequest().body(Map.of("errors", problems));
        Book book = found.get();
        book.copyFrom(request.toBook());
        return ResponseEntity.ok(books.save(book));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable("id") Long id) {
        if (!books.existsById(id)) return ResponseEntity.notFound().build();
        books.deleteById(id);
        return ResponseEntity.noContent().build();
    }
}
