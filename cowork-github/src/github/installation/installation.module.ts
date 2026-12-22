import {HttpModule} from '@nestjs/axios';
import {Module as nestModule} from '@nestjs/common';
import {KafkaProducerModule} from '../../kafka/kafka-producer.module.js';
import {GithubAuthModule} from '../auth/github-auth.module.js';
import {IssueHttpModule} from '../issue-http/issue-http.module.js';
import {LabelHttpModule} from '../label-http/label-http.module.js';
import {ProjectBoardModule} from '../project-board/project-board.module.js';
import {PullRequestModule} from '../pull-request/pull-request.module.js';
import {TimelineApiClient} from '../timeline/timeline-api.client.js';
import {TimelineSyncService} from '../timeline/timeline-sync.service.js';
import {GITHUB_HTTP_TIMEOUT_MS} from '../constants.js';
import {InstallationApiClient} from './client/installation-api.client.js';
import {GithubBackfillService} from './github-backfill.service.js';
import {GithubSyncCommandController} from './github-sync-command.controller.js';
import {GithubReadModelEventProducers} from './kafka/github-read-model-event-producers.js';
import {RepoEventProducer} from './kafka/repo-event.producer.js';
import {TeamGithubProducer} from './kafka/team-github.producer.js';
import {GithubSetupController} from './webhook/github-setup.controller.js';
import {GithubWebhookSignatureGuard} from './webhook/github-webhook-signature.guard.js';
import {GithubWebhookController} from './webhook/github-webhook.controller.js';

@nestModule({
	imports: [
		HttpModule.register({timeout: GITHUB_HTTP_TIMEOUT_MS}),
		GithubAuthModule,
		KafkaProducerModule,
		IssueHttpModule,
		PullRequestModule,
		LabelHttpModule,
		ProjectBoardModule,
	],
	providers: [
		InstallationApiClient,
		TimelineApiClient,
		TimelineSyncService,
		TeamGithubProducer,
		RepoEventProducer,
		GithubReadModelEventProducers,
		GithubBackfillService,
		GithubWebhookSignatureGuard,
	],
	controllers: [
		GithubWebhookController,
		GithubSetupController,
		GithubSyncCommandController,
	],
})
export class InstallationModule {}
