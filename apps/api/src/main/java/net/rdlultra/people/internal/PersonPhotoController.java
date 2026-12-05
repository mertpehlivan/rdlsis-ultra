package net.rdlultra.people.internal;

import jakarta.servlet.http.HttpServletRequest;
import net.rdlultra.shared.domain.DomainException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.UUID;

/**
 * Researcher profile photo. Upload and removal: the person or a manager whose people.manage scope contains them
 * (vekâleten düzenleme). The panel reads the photo with the same rule; the public site only for public profiles.
 */
@RestController
class PersonPhotoController {

    private final PersonPhotoService photos;
    private final PeopleAccess peopleAccess;

    PersonPhotoController(PersonPhotoService photos, PeopleAccess peopleAccess) {
        this.photos = photos;
        this.peopleAccess = peopleAccess;
    }

    record PhotoView(String version) {
    }

    @PostMapping("/api/v1/people/{personId}/photo")
    @PreAuthorize("@peopleAccess.canActFor(#personId)")
    PhotoView upload(@PathVariable UUID personId, HttpServletRequest req) throws IOException {
        byte[] bytes;
        try (InputStream in = req.getInputStream()) {
            bytes = in.readNBytes(PersonPhotoService.MAX_BYTES + 1);
        }
        String sha = photos.replace(personId, bytes, !peopleAccess.isOnBehalf(personId));
        return new PhotoView(sha.substring(0, 12));
    }

    @DeleteMapping("/api/v1/people/{personId}/photo")
    @PreAuthorize("@peopleAccess.canActFor(#personId)")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@PathVariable UUID personId) {
        photos.remove(personId, !peopleAccess.isOnBehalf(personId));
    }

    @GetMapping("/api/v1/people/{personId}/photo")
    @PreAuthorize("@peopleAccess.canActFor(#personId)")
    ResponseEntity<byte[]> panelPhoto(@PathVariable UUID personId,
                                      @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        var photo = photos.forPerson(personId).orElseThrow(() -> new DomainException.NotFound("Photo", personId.toString()));
        return serve(photo, ifNoneMatch, CacheControl.noCache().cachePrivate());
    }

    /**
     * Small avatar of a colleague for author / participant lists: any signed-in user, for people they may see in
     * the colleague picker. Short private cache (a photo can change or a profile be hidden); 404 when there is none.
     */
    @GetMapping("/api/v1/people/{personId}/avatar")
    @PreAuthorize("isAuthenticated()")
    ResponseEntity<byte[]> colleagueAvatar(@PathVariable UUID personId,
                                           @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        var photo = photos.forColleague(personId, peopleAccess.lookupScope())
                .orElseThrow(() -> new DomainException.NotFound("Photo", personId.toString()));
        return serve(photo, ifNoneMatch, CacheControl.maxAge(Duration.ofMinutes(5)).cachePrivate());
    }

    /**
     * Public photo of a public researcher profile. The URL carries the content version ({@code ?v=}), so a matching
     * version may be cached for good; without it browsers revalidate (a profile can be hidden at any time).
     */
    @GetMapping("/api/v1/public/researchers/{slug}/photo")
    ResponseEntity<byte[]> publicPhoto(@PathVariable String slug, @RequestParam(required = false) String v,
                                       @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        var photo = photos.forPublicProfile(slug).orElseThrow(() -> new DomainException.NotFound("Photo", slug));
        boolean versioned = v != null && v.length() >= 8 && photo.sha256().startsWith(v);
        var cache = versioned ? CacheControl.maxAge(Duration.ofDays(30)).cachePublic() : CacheControl.noCache().cachePublic();
        return serve(photo, ifNoneMatch, cache);
    }

    private static ResponseEntity<byte[]> serve(PersonPhotoService.Photo photo, String ifNoneMatch, CacheControl cache) {
        String etag = "\"" + photo.sha256() + "\"";
        if (etag.equals(ifNoneMatch)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(etag).cacheControl(cache).build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(photo.contentType()))
                .eTag(etag)
                .cacheControl(cache)
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'; sandbox")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"photo\"")
                .body(photo.bytes());
    }
}
