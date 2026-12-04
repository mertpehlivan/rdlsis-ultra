package net.rdlultra.publicsite.internal;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/publicsite")
@PreAuthorize("hasPermission('institution', 'publicsite.manage')")
class PublicSiteAdminController {

    private final CmsService cms;

    PublicSiteAdminController(CmsService cms) {
        this.cms = cms;
    }

    @GetMapping("/pages")
    List<CmsService.PageView> pages() {
        return cms.all();
    }

    /** One page including drafts (admin editor). */
    @GetMapping("/pages/{id}")
    CmsService.PageView page(@PathVariable UUID id) {
        return cms.byId(id);
    }

    @PostMapping("/pages")
    @ResponseStatus(HttpStatus.CREATED)
    CmsService.PageView create(@RequestBody CmsService.PageInput in) {
        return cms.create(in);
    }

    @PutMapping("/pages/{id}")
    CmsService.PageView update(@PathVariable UUID id, @RequestBody CmsService.PageInput in) {
        return cms.update(id, in);
    }

    @DeleteMapping("/pages/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id) {
        cms.delete(id);
    }

    record RedirectInput(String fromPath, String toPath) {
    }

    @GetMapping("/redirects")
    List<CmsService.Redirect> redirects(@RequestParam(required = false) String q) {
        return cms.redirects(q);
    }

    @PostMapping("/redirects")
    @ResponseStatus(HttpStatus.CREATED)
    CmsService.Redirect addRedirect(@RequestBody RedirectInput in) {
        return cms.addRedirect(in.fromPath(), in.toPath(), "MANUAL");
    }

    @DeleteMapping("/redirects/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteRedirect(@PathVariable UUID id) {
        cms.deleteRedirect(id);
    }
}
