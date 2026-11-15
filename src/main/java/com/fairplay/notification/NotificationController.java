package com.fairplay.notification;

import com.fairplay.auth.security.CurrentUser;
import com.fairplay.common.api.ApiException;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/me/notifications")
@RequiredArgsConstructor
public class NotificationController {
    private final NotificationService notificationService;
    public record UnreadCount(long unreadCount) { }

    @GetMapping
    public NotificationPageResponse list(Principal principal,
            @RequestParam(defaultValue = "ALL") NotificationFilter filter,
            @RequestParam(defaultValue = "false") String accessibleOnly,
            @Positive @Max(100) @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String cursor) {
        if (!accessibleOnly.equals("true") && !accessibleOnly.equals("false")) throw ApiException.invalidRequest();
        return notificationService.list(CurrentUser.id(principal), filter, accessibleOnly.equals("true"), size, cursor);
    }

    @GetMapping("/unread-count")
    public UnreadCount count(Principal principal) { return new UnreadCount(notificationService.unreadCount(CurrentUser.id(principal))); }

    @PatchMapping("/{id}/read")
    public ResponseEntity<Void> read(Principal principal, @Positive @PathVariable long id) {
        notificationService.read(CurrentUser.id(principal), id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/read-all")
    public ResponseEntity<Void> readAll(Principal principal) {
        notificationService.readAll(CurrentUser.id(principal));
        return ResponseEntity.noContent().build();
    }
}
