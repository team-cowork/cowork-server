import {Global as global, Module as nestModule} from '@nestjs/common';
import {AppConfigService} from './app-config.service.js';

@global()
@nestModule({
	providers: [AppConfigService],
	exports: [AppConfigService],
})
export class AppConfigModule {}
