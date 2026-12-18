package com.getit.chat;

import com.getit.chat.dto.AdminDisputeChatResponse;
import com.getit.common.security.CurrentUserProvider;
import com.getit.common.web.QueryParameters;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/disputes/{disputeId}")
public class AdminDisputeChatController {
    private final AdminDisputeChatService service;
    private final CurrentUserProvider users;

    public AdminDisputeChatController(AdminDisputeChatService service, CurrentUserProvider users) {
        this.service = service;
        this.users = users;
    }

    @GetMapping("/chat")
    public AdminDisputeChatResponse chat(@PathVariable long disputeId,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) String limit,
            HttpServletRequest request) {
        QueryParameters.requireOnly(request, "cursor", "limit");
        return service.chat(disputeId, users.requireUserId(), cursor, limit);
    }

    @GetMapping("/chat-images/{imageId}")
    public ResponseEntity<Resource> image(@PathVariable long disputeId, @PathVariable long imageId,
            HttpServletRequest request) {
        QueryParameters.requireOnly(request);
        var image = service.image(disputeId, imageId);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(image.mimeType()))
                .contentLength(image.size()).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .header("X-Content-Type-Options", "nosniff").body(image.resource());
    }
}
// CI 범위 측정용(병합하지 않는다)
