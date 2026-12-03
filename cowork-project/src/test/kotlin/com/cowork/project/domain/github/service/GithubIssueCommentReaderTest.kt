package com.cowork.project.domain.github.service

import com.cowork.project.domain.github.entity.GithubIssueCommentProjection
import com.cowork.project.domain.github.repository.GithubIssueCommentProjectionRepository
import com.cowork.project.domain.github.repository.GithubRepoProjectionRepository
import com.cowork.project.domain.github.repository.GithubSyncMarkerRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.springframework.http.HttpStatus
import team.themoment.sdk.exception.ExpectedException
import java.time.Instant
import java.util.Optional

class GithubIssueCommentReaderTest :
    DescribeSpec({

        lateinit var repository: GithubIssueCommentProjectionRepository
        lateinit var markerRepository: GithubSyncMarkerRepository
        lateinit var reader: GithubIssueCommentReader

        beforeEach {
            repository = mockk()
            markerRepository = mockk()
            val repoProjectionRepository = mockk<GithubRepoProjectionRepository>()
            every { repoProjectionRepository.findById(any()) } returns Optional.empty()
            reader = GithubIssueCommentReader(repository, GithubSyncMarkers(markerRepository, repoProjectionRepository))
        }

        fun projection(commentId: Long) = GithubIssueCommentProjection(
            id = "my-org/my-repo#$commentId",
            owner = "my-org",
            repo = "my-repo",
            commentId = commentId,
            parentType = "ISSUE",
            parentNumber = 7,
            author = "octocat",
            body = "comment-$commentId",
            htmlUrl = "https://github.com/my-org/my-repo/issues/7#issuecomment-$commentId",
            githubCreatedAt = "2026-01-01T00:00:00Z",
            githubUpdatedAt = "2026-01-02T00:00:00Z",
            sourceOccurredAt = Instant.EPOCH,
        )

        describe("GithubIssueCommentReader 클래스의 listComments 메서드는") {
            context("repo의 댓글 동기화 마커가 없는 경우") {
                it("목록을 조회하지 않고 503을 던진다") {
                    every { markerRepository.existsById("ISSUE_COMMENT:my-org/my-repo") } returns false

                    val ex = shouldThrow<ExpectedException> { reader.listComments("my-org", "my-repo", 7) }

                    ex.statusCode shouldBe HttpStatus.SERVICE_UNAVAILABLE
                    verify(exactly = 0) {
                        repository.findTop100ByOwnerAndRepoAndParentNumberAndDeletedFalseOrderByGithubCreatedAtAsc(
                            any(),
                            any(),
                            any(),
                        )
                    }
                }
            }

            context("동기화된 repo의 댓글을 요청한 경우") {
                it("DB에서 100건으로 제한 조회한 결과를 그 순서대로 반환한다") {
                    every { markerRepository.existsById("ISSUE_COMMENT:my-org/my-repo") } returns true
                    every {
                        repository.findTop100ByOwnerAndRepoAndParentNumberAndDeletedFalseOrderByGithubCreatedAtAsc(
                            "my-org",
                            "my-repo",
                            7,
                        )
                    } returns (1L..100L).map(::projection)

                    val result = reader.listComments("my-org", "my-repo", 7)

                    result.map { it.id } shouldBe (1L..100L).toList()
                    result.first().body shouldBe "comment-1"
                }
            }
        }
    })
