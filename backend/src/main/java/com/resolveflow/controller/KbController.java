package com.resolveflow.controller;

import com.resolveflow.common.api.ApiResponse;
import com.resolveflow.model.dto.CreateKbArticleDTO;
import com.resolveflow.model.dto.ReviewKbDraftDTO;
import com.resolveflow.model.dto.UpdateKbAclDTO;
import com.resolveflow.model.dto.UpdateKbArticleDTO;
import com.resolveflow.model.vo.KbArticleVO;
import com.resolveflow.model.vo.KbDraftVO;
import com.resolveflow.service.KbService;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 知识库 ACL 管理、重索引与 AI 结单 SOP 草稿审核发布控制器。 */
@RestController
@RequestMapping("/api/v1/kb")
@RequiredArgsConstructor
public class KbController {

    private final KbService kbService;

    @GetMapping("/articles")
    @PreAuthorize("hasAnyRole('L1_AGENT','L2_EXPERT','ADMIN')")
    public ApiResponse<List<KbArticleVO>> listArticles(
            @RequestParam(required = false) String visibilityScope) {
        return ApiResponse.ok(kbService.listArticles(visibilityScope));
    }

    @PostMapping("/articles")
    @PreAuthorize("hasAnyRole('L2_EXPERT','ADMIN')")
    public ApiResponse<KbArticleVO> createArticle(@Valid @RequestBody CreateKbArticleDTO dto) {
        return ApiResponse.ok(kbService.createArticle(dto));
    }

    @PutMapping("/articles/{articleId}")
    @PreAuthorize("hasAnyRole('L2_EXPERT','ADMIN')")
    public ApiResponse<KbArticleVO> updateArticle(
            @PathVariable Long articleId,
            @Valid @RequestBody UpdateKbArticleDTO dto) {
        return ApiResponse.ok(kbService.updateArticle(articleId, dto));
    }

    @PutMapping("/articles/{articleId}/acl")
    @PreAuthorize("hasAnyRole('L2_EXPERT','ADMIN')")
    public ApiResponse<KbArticleVO> updateArticleAcl(
            @PathVariable Long articleId,
            @Valid @RequestBody UpdateKbAclDTO dto) {
        return ApiResponse.ok(kbService.updateArticleAcl(articleId, dto));
    }

    @PostMapping("/articles/{articleId}/reindex")
    @PreAuthorize("hasAnyRole('L2_EXPERT','ADMIN')")
    public ApiResponse<KbArticleVO> reindexArticle(@PathVariable Long articleId) {
        return ApiResponse.ok(kbService.reindexArticle(articleId));
    }

    @PostMapping("/articles/{articleId}/archive")
    @PreAuthorize("hasAnyRole('L2_EXPERT','ADMIN')")
    public ApiResponse<Void> archiveArticle(@PathVariable Long articleId) {
        kbService.archiveArticle(articleId);
        return ApiResponse.ok();
    }

    @GetMapping("/drafts")
    @PreAuthorize("hasAnyRole('L1_AGENT','L2_EXPERT','ADMIN')")
    public ApiResponse<List<KbDraftVO>> listDrafts(
            @RequestParam(required = false) String reviewStatus) {
        return ApiResponse.ok(kbService.listDrafts(reviewStatus));
    }

    @PostMapping("/drafts/{draftId}/review")
    @PreAuthorize("hasAnyRole('L2_EXPERT','ADMIN')")
    public ApiResponse<KbDraftVO> reviewDraft(
            @PathVariable Long draftId,
            @Valid @RequestBody ReviewKbDraftDTO dto) {
        return ApiResponse.ok(kbService.reviewDraft(draftId, dto));
    }
}
