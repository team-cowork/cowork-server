/**
 GitHub 이슈 생성 처리 결과를 전달하는 Kafka 이벤트 페이로드.

 github-integration 서비스가 발행하고 chat 서비스가 소비한다.
 */
export type GithubIssueResultEvent = {
	channelId: number;
	teamId: number;
	projectId?: number;
	/**
    이슈 생성 성공 여부
    */
	success: boolean;
	/**
    생성된 이슈의 GitHub URL; `success`가 true일 때만 존재
    */
	issueUrl?: string;
	/**
    생성된 이슈 번호; `success`가 true일 때만 존재
    */
	issueNumber?: number;
	errorCode?: 'ISSUE_CREATION_UNCONFIRMED';
	error?: string;
};
