import {HttpModule} from '@nestjs/axios';
import {Module as nestModule} from '@nestjs/common';
import {GithubAuthModule} from '../auth/github-auth.module.js';
import {GITHUB_HTTP_TIMEOUT_MS} from '../constants.js';
import {LabelHttpApiClient} from './client/label-http-api.client.js';
import {LabelHttpService} from './label-http.service.js';

@nestModule({
	imports: [HttpModule.register({timeout: GITHUB_HTTP_TIMEOUT_MS}), GithubAuthModule],
	providers: [
		LabelHttpApiClient,
		LabelHttpService,
	],
	exports: [LabelHttpService],
})
export class LabelHttpModule {}
