import {HttpModule} from '@nestjs/axios';
import {Module as nestModule} from '@nestjs/common';
import {GithubAuthModule} from '../auth/github-auth.module.js';
import {IssueHttpApiClient} from './client/issue-http-api.client.js';
import {IssueHttpService} from './issue-http.service.js';

@nestModule({
	imports: [HttpModule, GithubAuthModule],
	providers: [
		IssueHttpApiClient,
		IssueHttpService,
	],
	exports: [IssueHttpService],
})
export class IssueHttpModule {}
