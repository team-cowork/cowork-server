export type IssueResultEvent = {
	channelId: number;
	teamId: number;
	success: boolean;
	issueUrl?: string;
	issueNumber?: number;
	errorCode?: 'ISSUE_CREATION_UNCONFIRMED';
	error?: string;
};
