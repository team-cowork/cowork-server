import {HttpModule} from '@nestjs/axios';
import {Module as nestModule, type OnModuleDestroy} from '@nestjs/common';
import {KafkaProducerModule} from '../kafka/kafka-producer.module.js';
import {GithubAuthModule} from './auth/github-auth.module.js';
import {GithubApiClient} from './client/github-api.client.js';
import {IssueCreationHistory} from './issue/issue-creation-history.js';
import {IssueService} from './issue/issue.service.js';
import {LabelService} from './issue/label.service.js';
import {stopGithubRateLimitWaits} from './github-rate-limit.js';
import {GithubController} from './github.controller.js';
import {IssueResultProducer} from './kafka/issue-result.producer.js';
import {InstallationModule} from './installation/installation.module.js';
import {IssueHttpModule} from './issue-http/issue-http.module.js';
import {IssueWriteModule} from './issue-write/issue-write.module.js';
import {LabelHttpModule} from './label-http/label-http.module.js';
import {PullRequestModule} from './pull-request/pull-request.module.js';
import {GITHUB_HTTP_TIMEOUT_MS} from './constants.js';

@nestModule({
	imports: [
		HttpModule.register({timeout: GITHUB_HTTP_TIMEOUT_MS}),
		GithubAuthModule,
		KafkaProducerModule,
		PullRequestModule,
		IssueHttpModule,
		LabelHttpModule,
		IssueWriteModule,
		InstallationModule,
	],
	providers: [
		GithubApiClient,
		LabelService,
		IssueCreationHistory,
		IssueService,
		IssueResultProducer,
	],
	controllers: [GithubController],
})
export class GithubModule implements OnModuleDestroy {
	onModuleDestroy(): void {
		stopGithubRateLimitWaits();
	}
}
