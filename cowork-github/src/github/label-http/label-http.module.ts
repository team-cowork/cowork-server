import {HttpModule} from '@nestjs/axios';
import {Module as nestModule} from '@nestjs/common';
import {GithubAuthModule} from '../auth/github-auth.module.js';
import {LabelHttpApiClient} from './client/label-http-api.client.js';
import {LabelHttpService} from './label-http.service.js';

@nestModule({
	imports: [HttpModule, GithubAuthModule],
	providers: [
		LabelHttpApiClient,
		LabelHttpService,
	],
	exports: [LabelHttpService],
})
export class LabelHttpModule {}
