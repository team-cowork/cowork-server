import {readFileSync} from 'node:fs';
import {ValidationPipe} from '@nestjs/common';
import {NestFactory} from '@nestjs/core';
import {type MicroserviceOptions, Transport} from '@nestjs/microservices';
import {Logger as PinoLogger} from 'nestjs-pino';
import {monitorProcessExceptions} from './unhandled-exception.js';
import {AppConfigService} from './config/app-config.service.js';
import {setupSwagger} from './config/swagger.js';

async function bootstrap() {
	const {AppModule: appModule} = await import('./app.module.js');
	const app = await NestFactory.create(appModule, {rawBody: true, bufferLogs: true, abortOnError: false});
	app.useLogger(app.get(PinoLogger));
	const config = app.get(AppConfigService);

	app.connectMicroservice<MicroserviceOptions>({
		transport: Transport.KAFKA,
		options: {
			client: {
				...config.kafkaClientConfig,
			},
			consumer: {
				groupId: config.kafkaGroupId,
				allowAutoTopicCreation: false,
			},
			// Topics without a committed offset start from the beginning so commands published
			// before this consumer first joins are not skipped.
			subscribe: {
				fromBeginning: true,
			},
			run: {
				autoCommit: false,
			},
		},
	});

	app.useGlobalPipes(new ValidationPipe({whitelist: true}));
	// Bun runs as PID 1, so exit after shutdown hooks instead of re-sending the signal.
	app.enableShutdownHooks(['SIGTERM', 'SIGINT'], {useProcessExit: true});
	const {version} = JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8')) as {version: string};
	setupSwagger(app, version);

	await app.startAllMicroservices();
	await app.listen(config.port);
}

monitorProcessExceptions();
await bootstrap();
