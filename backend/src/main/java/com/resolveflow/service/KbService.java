package com.resolveflow.service;

import com.resolveflow.model.dto.CreateKbArticleDTO;
import com.resolveflow.model.dto.ReviewKbDraftDTO;
import com.resolveflow.model.dto.UpdateKbAclDTO;
import com.resolveflow.model.dto.UpdateKbArticleDTO;
import com.resolveflow.model.vo.KbArticleVO;
import com.resolveflow.model.vo.KbDraftVO;
import java.util.List;

/** 正式知识库 ACL 管理与 AI 提炼 SOP 草稿审核发布服务接口。 */
public interface KbService {

    List<KbArticleVO> listArticles(String visibilityScope);

    KbArticleVO createArticle(CreateKbArticleDTO dto);

    KbArticleVO updateArticle(Long articleId, UpdateKbArticleDTO dto);

    KbArticleVO updateArticleAcl(Long articleId, UpdateKbAclDTO dto);

    /** 手动触发单篇知识库重建 Milvus 索引（含失败 Outbox 补偿）。 */
    KbArticleVO reindexArticle(Long articleId);

    /** 下架归档过时知识文档，并在事务提交后同步清理向量索引。 */
    void archiveArticle(Long articleId);

    List<KbDraftVO> listDrafts(String reviewStatus);

    /** 乐观锁审核草稿；发布时写入/更新 kb_article 并在 AfterCommit 同步 Milvus 新版本。 */
    KbDraftVO reviewDraft(Long draftId, ReviewKbDraftDTO dto);
}
