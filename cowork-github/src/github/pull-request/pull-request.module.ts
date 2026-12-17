import {HttpModule} from '@nestjs/axios';
import {Module as nestModule} from '@nestjs/common';
import {GithubAuthModule} from '../auth/github-auth.module.js';
import {InternalApiKeyGuard} from '../common/guards/internal-api-key.guard.js';
import {GITHUB_HTTP_TIMEOUT_MS} from '../constants.js';
import {PullRequestApiClient} from './client/pull-request-api.client.js';
import {PullRequestHttpController} from './pull-request-http.controller.js';
import {PullRequestService} from './pull-request.service.js';

@nestModule({
	imports: [HttpModule.register({timeout: GITHUB_HTTP_TIMEOUT_MS}), GithubAuthModule],
	providers: [
		PullRequestApiClient,
		PullRequestService,
		InternalApiKeyGuard,
	],
	controllers: [PullRequestHttpController],
	exports: [PullRequestService],
})
export class PullRequestModule {}
