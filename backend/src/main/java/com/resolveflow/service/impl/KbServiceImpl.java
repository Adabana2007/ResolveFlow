package com.resolveflow.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.resolveflow.common.api.ErrorCodeEnum;
import com.resolveflow.common.context.AuthUser;
import com.resolveflow.common.context.UserContextHolder;
import com.resolveflow.common.exception.BusinessException;
import com.resolveflow.common.tx.AfterCommitExecutor;
import com.resolveflow.config.ResolveFlowProperties;
import com.resolveflow.manager.AiGatewayManager;
import com.resolveflow.manager.OutboxManager;
import com.resolveflow.mapper.AiCallLogMapper;
import com.resolveflow.mapper.KbArticleMapper;
import com.resolveflow.mapper.KbDraftMapper;
import com.resolveflow.mapper.SysUserMapper;
import com.resolveflow.mapper.TicketMapper;
import com.resolveflow.model.dto.AiEvolveSopResponseDTO;
import com.resolveflow.model.dto.AiKbPublishRequestDTO;
import com.resolveflow.model.dto.CreateKbArticleDTO;
import com.resolveflow.model.dto.ReviewKbDraftDTO;
import com.resolveflow.model.dto.UpdateKbAclDTO;
import com.resolveflow.model.dto.UpdateKbArticleDTO;
import com.resolveflow.model.entity.AiCallLogDO;
import com.resolveflow.model.entity.KbArticleDO;
import com.resolveflow.model.entity.KbDraftDO;
import com.resolveflow.model.entity.SysUserDO;
import com.resolveflow.model.entity.TicketDO;
import com.resolveflow.model.vo.KbArticleVO;
import com.resolveflow.model.vo.KbDraftVO;
import com.resolveflow.service.KbService;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 知识库与 SOP 草稿审核发布实现：保障乐观锁防重入与事务提交后原子同步 Milvus。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KbServiceImpl implements KbService {

    private static final Set<String> VALID_SCOPES = Set.of("PUBLIC", "GROUP", "EXPERT");
    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() { };

    private final KbArticleMapper kbArticleMapper;
    private final KbDraftMapper kbDraftMapper;
    private final TicketMapper ticketMapper;
    private final SysUserMapper sysUserMapper;
    private final AiCallLogMapper aiCallLogMapper;
    private final AiGatewayManager aiGatewayManager;
    private final OutboxManager outboxManager;
    private final AfterCommitExecutor afterCommitExecutor;
    private final ObjectMapper objectMapper;
    private final ResolveFlowProperties properties;

    @Override
    public List<KbArticleVO> listArticles(String visibilityScope) {
        AuthUser user = UserContextHolder.requireCurrentUser();
        LambdaQueryWrapper<KbArticleDO> wrapper = new LambdaQueryWrapper<KbArticleDO>()
                .select(
                        KbArticleDO::getId,
                        KbArticleDO::getTitle,
                        KbArticleDO::getContentMd,
                        KbArticleDO::getVisibilityScope,
                        KbArticleDO::getAclTags,
                        KbArticleDO::getActiveVersion,
                        KbArticleDO::getSourceTicketId,
                        KbArticleDO::getReuseCount,
                        KbArticleDO::getStatus,
                        KbArticleDO::getUpdateTime)
                .eq(KbArticleDO::getTenantId, user.tenantId())
                .eq(KbArticleDO::getStatus, "ACTIVE")
                .orderByDesc(KbArticleDO::getUpdateTime);
        if (visibilityScope != null && !visibilityScope.isBlank()) {
            wrapper.eq(KbArticleDO::getVisibilityScope, normalizeScope(visibilityScope));
        }
        List<KbArticleDO> rows = kbArticleMapper.selectList(wrapper);
        return rows == null ? List.of() : rows.stream().map(this::toArticleVO).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public KbArticleVO createArticle(CreateKbArticleDTO dto) {
        AuthUser user = UserContextHolder.requireCurrentUser();
        String scope = normalizeScope(dto.getVisibilityScope());
        List<String> tags = normalizeTags(dto.getAclTags());

        KbArticleDO article = new KbArticleDO();
        article.setTenantId(user.tenantId());
        article.setTitle(dto.getTitle().trim());
        article.setContentMd(dto.getContentMd().trim());
        article.setVisibilityScope(scope);
        article.setAclTags(toJson(tags));
        article.setActiveVersion(1);
        article.setReuseCount(0);
        article.setStatus("ACTIVE");
        article.setVersion(0);
        kbArticleMapper.insert(article);

        scheduleMilvusPublishAfterCommit(article, tags, user.userId());
        return toArticleVO(article);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public KbArticleVO updateArticle(Long articleId, UpdateKbArticleDTO dto) {
        AuthUser user = UserContextHolder.requireCurrentUser();
        KbArticleDO article = kbArticleMapper.selectOne(new LambdaQueryWrapper<KbArticleDO>()
                .eq(KbArticleDO::getId, articleId)
                .eq(KbArticleDO::getTenantId, user.tenantId()));
        if (article == null) {
            throw new BusinessException(ErrorCodeEnum.NOT_FOUND, "KB article not found: id=" + articleId);
        }

        String scope = normalizeScope(dto.getVisibilityScope());
        List<String> tags = normalizeTags(dto.getAclTags());
        article.setTitle(dto.getTitle().trim());
        article.setContentMd(dto.getContentMd().trim());
        article.setVisibilityScope(scope);
        article.setAclTags(toJson(tags));
        article.setActiveVersion((article.getActiveVersion() == null ? 1 : article.getActiveVersion()) + 1);
        int updated = kbArticleMapper.updateById(article);
        if (updated != 1) {
            throw new BusinessException(ErrorCodeEnum.CONCURRENT_CONFLICT, "KB article modified concurrently");
        }

        scheduleMilvusPublishAfterCommit(article, tags, user.userId());
        return toArticleVO(article);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public KbArticleVO updateArticleAcl(Long articleId, UpdateKbAclDTO dto) {
        AuthUser user = UserContextHolder.requireCurrentUser();
        KbArticleDO article = kbArticleMapper.selectOne(new LambdaQueryWrapper<KbArticleDO>()
                .eq(KbArticleDO::getId, articleId)
                .eq(KbArticleDO::getTenantId, user.tenantId()));
        if (article == null) {
            throw new BusinessException(ErrorCodeEnum.NOT_FOUND, "KB article not found: id=" + articleId);
        }

        String scope = normalizeScope(dto.getVisibilityScope());
        List<String> tags = normalizeTags(dto.getAclTags());
        article.setVisibilityScope(scope);
        article.setAclTags(toJson(tags));
        // ACL 权限变更必须递增向量版本并校验乐观锁，确保并发编辑不互相覆盖且旧权限立即失效。
        article.setActiveVersion((article.getActiveVersion() == null ? 1 : article.getActiveVersion()) + 1);
        int updated = kbArticleMapper.updateById(article);
        if (updated != 1) {
            throw new BusinessException(ErrorCodeEnum.CONCURRENT_CONFLICT, "KB article modified concurrently");
        }

        scheduleMilvusPublishAfterCommit(article, tags, user.userId());
        return toArticleVO(article);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public KbArticleVO reindexArticle(Long articleId) {
        AuthUser user = UserContextHolder.requireCurrentUser();
        KbArticleDO article = kbArticleMapper.selectOne(new LambdaQueryWrapper<KbArticleDO>()
                .eq(KbArticleDO::getId, articleId)
                .eq(KbArticleDO::getTenantId, user.tenantId()));
        if (article == null) {
            throw new BusinessException(ErrorCodeEnum.NOT_FOUND, "KB article not found: id=" + articleId);
        }
        List<String> tags = parseTags(article.getAclTags());
        if (tags.isEmpty()) {
            tags = List.of("PUBLIC");
        }
        scheduleMilvusPublishAfterCommit(article, tags, user.userId());
        return toArticleVO(article);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void archiveArticle(Long articleId) {
        AuthUser user = UserContextHolder.requireCurrentUser();
        KbArticleDO article = kbArticleMapper.selectOne(new LambdaQueryWrapper<KbArticleDO>()
                .eq(KbArticleDO::getId, articleId)
                .eq(KbArticleDO::getTenantId, user.tenantId()));
        if (article == null) {
            throw new BusinessException(ErrorCodeEnum.NOT_FOUND, "知识文档不存在");
        }
        article.setStatus("ARCHIVED");
        int updated = kbArticleMapper.updateById(article);
        if (updated != 1) {
            throw new BusinessException(ErrorCodeEnum.CONCURRENT_CONFLICT, "文档已被他人并发修改，请刷新后重试");
        }
        if (properties.getAi().isKbPublishEnabled()) {
            String traceId = MDC.get("traceId");
            afterCommitExecutor.runAfterCommit(
                    "archive-kb-" + article.getId(),
                    () -> aiGatewayManager.callKbArchive(String.valueOf(article.getTenantId()), article.getId(), traceId));
        }
    }

    @Override
    public List<KbDraftVO> listDrafts(String reviewStatus) {
        AuthUser user = UserContextHolder.requireCurrentUser();
        LambdaQueryWrapper<KbDraftDO> wrapper = new LambdaQueryWrapper<KbDraftDO>()
                .eq(KbDraftDO::getTenantId, user.tenantId())
                .orderByDesc(KbDraftDO::getCreateTime);
        if (reviewStatus != null && !reviewStatus.isBlank()) {
            wrapper.eq(KbDraftDO::getReviewStatus, reviewStatus.trim().toUpperCase());
        }
        List<KbDraftDO> drafts = kbDraftMapper.selectList(wrapper);
        if (drafts == null || drafts.isEmpty()) {
            return List.of();
        }

        Set<Long> matchedIds = drafts.stream()
                .map(KbDraftDO::getMatchedArticleId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Set<Long> ticketIds = drafts.stream()
                .map(KbDraftDO::getSourceTicketId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Set<Long> reviewerIds = drafts.stream()
                .map(KbDraftDO::getReviewerId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        Map<Long, KbArticleDO> matchedMap = matchedIds.isEmpty()
                ? Map.of()
                : kbArticleMapper.selectList(new LambdaQueryWrapper<KbArticleDO>()
                                .select(KbArticleDO::getId, KbArticleDO::getTitle, KbArticleDO::getContentMd)
                                .eq(KbArticleDO::getTenantId, user.tenantId())
                                .in(KbArticleDO::getId, matchedIds))
                        .stream()
                        .collect(Collectors.toMap(KbArticleDO::getId, a -> a, (a, b) -> a));
        Map<Long, TicketDO> ticketMap = ticketIds.isEmpty()
                ? Map.of()
                : ticketMapper.selectList(new LambdaQueryWrapper<TicketDO>()
                                .select(TicketDO::getId, TicketDO::getTicketNo, TicketDO::getTitle)
                                .eq(TicketDO::getTenantId, user.tenantId())
                                .in(TicketDO::getId, ticketIds))
                        .stream()
                        .collect(Collectors.toMap(TicketDO::getId, t -> t, (a, b) -> a));
        Map<Long, String> reviewerNames = reviewerIds.isEmpty()
                ? Map.of()
                : sysUserMapper.selectList(new LambdaQueryWrapper<SysUserDO>()
                                .select(SysUserDO::getId, SysUserDO::getDisplayName, SysUserDO::getUsername)
                                .eq(SysUserDO::getTenantId, user.tenantId())
                                .in(SysUserDO::getId, reviewerIds))
                        .stream()
                        .collect(Collectors.toMap(
                                SysUserDO::getId,
                                u -> u.getDisplayName() != null && !u.getDisplayName().isBlank()
                                        ? u.getDisplayName()
                                        : u.getUsername(),
                                (a, b) -> a));

        return drafts.stream()
                .map(d -> toDraftVO(
                        d,
                        matchedMap.get(d.getMatchedArticleId()),
                        ticketMap.get(d.getSourceTicketId()),
                        d.getReviewerId() == null ? null : reviewerNames.get(d.getReviewerId())))
                .toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public KbDraftVO reviewDraft(Long draftId, ReviewKbDraftDTO dto) {
        AuthUser user = UserContextHolder.requireCurrentUser();
        String action = dto.getAction().trim().toUpperCase();
        if (!"PUBLISH".equals(action) && !"REJECT".equals(action)) {
            throw new BusinessException(ErrorCodeEnum.BAD_REQUEST, "action must be PUBLISH or REJECT");
        }

        KbDraftDO draft = kbDraftMapper.selectOne(new LambdaQueryWrapper<KbDraftDO>()
                .eq(KbDraftDO::getId, draftId)
                .eq(KbDraftDO::getTenantId, user.tenantId()));
        if (draft == null) {
            throw new BusinessException(ErrorCodeEnum.NOT_FOUND, "KB draft not found: id=" + draftId);
        }
        if (!"PENDING".equals(draft.getReviewStatus())) {
            throw new BusinessException(ErrorCodeEnum.CONCURRENT_CONFLICT, "KB draft already reviewed");
        }

        String targetStatus = "PUBLISH".equals(action) ? "PUBLISHED" : "REJECTED";
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        int updated = kbDraftMapper.reviewDraftOptimistically(
                draft.getId(),
                user.tenantId(),
                targetStatus,
                user.userId(),
                dto.getReviewComment(),
                draft.getVersion(),
                now);
        if (updated != 1) {
            throw new BusinessException(ErrorCodeEnum.CONCURRENT_CONFLICT, "KB draft reviewed concurrently");
        }

        if ("PUBLISH".equals(action)) {
            publishDraftToKbAndMilvus(draft, dto, user);
        }

        KbDraftDO refreshed = kbDraftMapper.selectById(draft.getId());
        KbArticleDO matched = refreshed.getMatchedArticleId() == null
                ? null
                : kbArticleMapper.selectById(refreshed.getMatchedArticleId());
        TicketDO sourceTicket = refreshed.getSourceTicketId() == null
                ? null
                : ticketMapper.selectOne(new LambdaQueryWrapper<TicketDO>()
                        .select(TicketDO::getId, TicketDO::getTicketNo, TicketDO::getTitle)
                        .eq(TicketDO::getId, refreshed.getSourceTicketId()));
        return toDraftVO(refreshed, matched, sourceTicket, user.displayName());
    }

    private void publishDraftToKbAndMilvus(KbDraftDO draft, ReviewKbDraftDTO dto, AuthUser user) {
        AiEvolveSopResponseDTO.StructuredSopDTO sop = parseStructuredSop(draft.getStructuredSop());
        String finalTitle = dto.getTitleOverride() != null && !dto.getTitleOverride().isBlank()
                ? dto.getTitleOverride().trim()
                : draft.getTitle();
        String finalMd = dto.getContentMdOverride() != null && !dto.getContentMdOverride().isBlank()
                ? dto.getContentMdOverride().trim()
                : renderSopMarkdown(finalTitle, sop);

        List<String> tags = dto.getAclTags() != null && !dto.getAclTags().isEmpty()
                ? normalizeTags(dto.getAclTags())
                : normalizeTags(sop != null && sop.getSuggestedAclTags() != null
                        ? sop.getSuggestedAclTags()
                        : List.of("PUBLIC"));
        String scope = dto.getVisibilityScope() != null && !dto.getVisibilityScope().isBlank()
                ? normalizeScope(dto.getVisibilityScope())
                : inferScopeFromTags(tags);

        KbArticleDO targetArticle = null;
        if ("UPDATE".equals(draft.getDedupAction()) && draft.getMatchedArticleId() != null) {
            targetArticle = kbArticleMapper.selectOne(new LambdaQueryWrapper<KbArticleDO>()
                    .eq(KbArticleDO::getId, draft.getMatchedArticleId())
                    .eq(KbArticleDO::getTenantId, user.tenantId()));
        }

        if (targetArticle != null) {
            targetArticle.setTitle(finalTitle);
            targetArticle.setContentMd(finalMd);
            targetArticle.setVisibilityScope(scope);
            targetArticle.setAclTags(toJson(tags));
            targetArticle.setActiveVersion((targetArticle.getActiveVersion() == null ? 1 : targetArticle.getActiveVersion()) + 1);
            int updated = kbArticleMapper.updateById(targetArticle);
            if (updated != 1) {
                throw new BusinessException(ErrorCodeEnum.CONCURRENT_CONFLICT, "Target KB article modified concurrently");
            }
        } else {
            targetArticle = new KbArticleDO();
            targetArticle.setTenantId(user.tenantId());
            targetArticle.setTitle(finalTitle);
            targetArticle.setContentMd(finalMd);
            targetArticle.setVisibilityScope(scope);
            targetArticle.setAclTags(toJson(tags));
            targetArticle.setActiveVersion(1);
            targetArticle.setSourceTicketId(draft.getSourceTicketId());
            targetArticle.setReuseCount(0);
            targetArticle.setStatus("ACTIVE");
            targetArticle.setVersion(0);
            kbArticleMapper.insert(targetArticle);
        }

        // 事务提交后再调用 Python 同步 Milvus，避免外部向量化耗时阻塞 PG 事务连接。
        scheduleMilvusPublishAfterCommit(targetArticle, tags, user.userId());
    }

    private void scheduleMilvusPublishAfterCommit(KbArticleDO article, List<String> tags, Long operatorId) {
        if (!properties.getAi().isKbPublishEnabled()) {
            return;
        }
        String traceId = MDC.get("traceId");
        AiKbPublishRequestDTO publishReq = AiKbPublishRequestDTO.builder()
                .tenantId(String.valueOf(article.getTenantId()))
                .articleId(article.getId())
                .version(article.getActiveVersion())
                .docType("SOP_MANUAL")
                .title(article.getTitle())
                .contentMd(article.getContentMd())
                .aclTags(tags)
                .sourceTicketId(article.getSourceTicketId())
                .build();

        afterCommitExecutor.runAfterCommit("publish-kb-" + article.getId(), () -> {
            AiGatewayManager.KbPublishCallOutcome outcome = aiGatewayManager.callKbPublish(publishReq, traceId);
            AiCallLogDO callLog = new AiCallLogDO();
            callLog.setTenantId(article.getTenantId());
            callLog.setTicketId(article.getSourceTicketId());
            callLog.setUserId(operatorId);
            callLog.setTraceId(outcome.traceId());
            callLog.setScene("KB_PUBLISH");
            if (outcome.response() != null && outcome.response().getMeta() != null) {
                callLog.setModelName(outcome.response().getMeta().getModelName());
                callLog.setPromptTokens(outcome.response().getMeta().getPromptTokens());
                callLog.setCompletionTokens(0);
                callLog.setTotalTokens(outcome.response().getMeta().getTotalTokens());
                callLog.setLatencyMs(outcome.response().getMeta().getLatencyMs());
            } else {
                callLog.setModelName("text-embedding-v3");
                callLog.setPromptTokens(0);
                callLog.setCompletionTokens(0);
                callLog.setTotalTokens(0);
                callLog.setLatencyMs(outcome.latencyMs());
            }
            callLog.setStatus(outcome.succeeded() ? "SUCCESS" : "FAILED");
            callLog.setErrorCode(outcome.errorCode());
            aiCallLogMapper.insert(callLog);

            // 快路径同步失败时转入 Outbox 异步补偿队列，保障 PG 权威版本/ACL 与 Milvus 最终一致。
            if (!outcome.succeeded()) {
                outboxManager.recordKbPublishCompensationEvent(
                        article.getTenantId(),
                        article.getId(),
                        article.getActiveVersion(),
                        operatorId,
                        outcome.traceId());
                log.warn("KB fast-path Milvus sync failed, queued Outbox compensation: articleId={}, version={}",
                        article.getId(), article.getActiveVersion());
            }
        });
    }

    private KbArticleVO toArticleVO(KbArticleDO entity) {
        return KbArticleVO.builder()
                .id(entity.getId())
                .title(entity.getTitle())
                .contentMd(entity.getContentMd())
                .visibilityScope(entity.getVisibilityScope())
                .aclTags(parseTags(entity.getAclTags()))
                .activeVersion(entity.getActiveVersion())
                .sourceTicketId(entity.getSourceTicketId())
                .reuseCount(entity.getReuseCount())
                .status(entity.getStatus())
                .updateTime(entity.getUpdateTime())
                .build();
    }

    private KbDraftVO toDraftVO(KbDraftDO draft, KbArticleDO matched, TicketDO sourceTicket, String reviewerName) {
        AiEvolveSopResponseDTO.StructuredSopDTO sop = parseStructuredSop(draft.getStructuredSop());
        return KbDraftVO.builder()
                .id(draft.getId())
                .sourceTicketId(draft.getSourceTicketId())
                .sourceTicketNo(sourceTicket != null ? sourceTicket.getTicketNo() : null)
                .sourceTicketTitle(sourceTicket != null ? sourceTicket.getTitle() : null)
                .title(draft.getTitle())
                .structuredSop(draft.getStructuredSop())
                .renderedMarkdown(renderSopMarkdown(draft.getTitle(), sop))
                .dedupAction(draft.getDedupAction())
                .matchedArticleId(draft.getMatchedArticleId())
                .matchedArticleTitle(matched != null ? matched.getTitle() : null)
                .matchedArticleContentMd(matched != null ? matched.getContentMd() : null)
                .similarityScore(draft.getSimilarityScore())
                .reviewStatus(draft.getReviewStatus())
                .reviewerId(draft.getReviewerId())
                .reviewerName(reviewerName)
                .reviewComment(draft.getReviewComment())
                .reviewedTime(draft.getReviewedTime())
                .version(draft.getVersion())
                .createTime(draft.getCreateTime())
                .build();
    }

    private String renderSopMarkdown(String title, AiEvolveSopResponseDTO.StructuredSopDTO sop) {
        if (sop == null) {
            return "# " + title;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(title).append("\n\n");
        if (sop.getSymptom() != null && !sop.getSymptom().isBlank()) {
            sb.append("## 现象\n").append(sop.getSymptom()).append("\n\n");
        }
        if (sop.getRootCause() != null && !sop.getRootCause().isBlank()) {
            sb.append("## 根因\n").append(sop.getRootCause()).append("\n\n");
        }
        if (sop.getTroubleshootingSteps() != null && !sop.getTroubleshootingSteps().isEmpty()) {
            sb.append("## 排查步骤\n");
            for (int i = 0; i < sop.getTroubleshootingSteps().size(); i++) {
                sb.append(i + 1).append(". ").append(sop.getTroubleshootingSteps().get(i)).append("\n");
            }
            sb.append("\n");
        }
        if (sop.getResolution() != null && !sop.getResolution().isBlank()) {
            sb.append("## 解决方案\n").append(sop.getResolution()).append("\n");
        }
        return sb.toString().trim();
    }

    private AiEvolveSopResponseDTO.StructuredSopDTO parseStructuredSop(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, AiEvolveSopResponseDTO.StructuredSopDTO.class);
        } catch (Exception ex) {
            log.warn("Failed to parse structured SOP JSON: {}", ex.getMessage());
            return null;
        }
    }

    private List<String> parseTags(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, STRING_LIST_TYPE);
        } catch (Exception ex) {
            log.warn("Failed to parse acl_tags JSON: {}", ex.getMessage());
            return List.of();
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("JSON serialization failed", ex);
        }
    }

    private String normalizeScope(String raw) {
        String scope = raw.trim().toUpperCase();
        if (!VALID_SCOPES.contains(scope)) {
            throw new BusinessException(ErrorCodeEnum.BAD_REQUEST, "Invalid visibilityScope: " + raw);
        }
        return scope;
    }

    private List<String> normalizeTags(List<String> raw) {
        List<String> cleaned = raw == null
                ? List.of()
                : raw.stream().filter(Objects::nonNull).map(String::trim).filter(s -> !s.isBlank()).distinct().toList();
        if (cleaned.isEmpty()) {
            throw new BusinessException(ErrorCodeEnum.BAD_REQUEST, "aclTags must not be empty");
        }
        return cleaned;
    }

    private String inferScopeFromTags(List<String> tags) {
        if (tags.contains("EXPERT")) {
            return "EXPERT";
        }
        if (tags.stream().anyMatch(t -> t.startsWith("GROUP:"))) {
            return "GROUP";
        }
        return "PUBLIC";
    }
}
