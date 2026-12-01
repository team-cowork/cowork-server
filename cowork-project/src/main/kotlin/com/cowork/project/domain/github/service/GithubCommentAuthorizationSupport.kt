package com.cowork.project.domain.github.service

import com.cowork.project.domain.project.service.ProjectAccessGuard
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import team.themoment.sdk.exception.ExpectedException

/**
 * 수정/삭제 시점에 댓글 작성자를 확인한다. [ProjectAccessGuard.canWrite]가 허용하는 프로젝트 수정 권한 보유자이면
 * 작성자 여부와 무관하게 통과시키고, 그 외에는 댓글 작성자 본인만 통과시킨다. 작성자는 로컬 projection에서
 * 확인하므로, 방금 만든 댓글이 아직 projection에 반영되지 않았으면 [GithubIssueCommentReader]가 404를 낸다.
 */
@Component
class GithubCommentAuthorizationSupport(
    private val githubRepoAccessResolver: GithubRepoAccessResolver,
    private val projectAccessGuard: ProjectAccessGuard,
    private val githubUsernameResolver: GithubUsernameResolver,
    private val githubIssueCommentReader: GithubIssueCommentReader,
) {

    fun authorize(userId: Long, projectId: Long, repoId: Long, commentId: Long): GithubRepoRef {
        val repo = githubRepoAccessResolver.resolveForRead(userId, projectId, repoId)
        // 예외를 던지는 resolveForModify를 쓰면 바깥 트랜잭션이 rollback-only로 표시되므로 boolean으로 판단한다.
        val project = projectAccessGuard.findProjectOrThrow(projectId)
        if (projectAccessGuard.canWrite(project, userId)) return repo

        val requesterGithubUsername = githubUsernameResolver.resolve(userId)
        val comment = githubIssueCommentReader.findComment(repo.owner, repo.repo, commentId)
        if (comment.author != requesterGithubUsername) {
            throw ExpectedException("본인이 작성한 댓글만 수정/삭제할 수 있습니다.", HttpStatus.FORBIDDEN)
        }
        return repo
    }
}
