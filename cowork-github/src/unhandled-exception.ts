import {writeFileSync} from 'node:fs';
import process from 'node:process';

const exceptionType = 'exception_type';
const stackTrace = 'stack_trace';

export function exceptionFields(reason: unknown) {
	if (!(reason instanceof Error)) {
		return {
			[exceptionType]: 'NonErrorThrown',
			message: typeof reason === 'string' ? reason : 'Unhandled exception',
		};
	}

	const type = reason.constructor?.name ?? 'Error';
	return {
		[exceptionType]: /^[$A-Z_a-z][\w$]{0,119}$/v.test(type) ? type : 'Error',
		[stackTrace]: reason.stack,
		message: reason.message,
	};
}

export function formatExceptionLog(entry: Record<string, unknown>) {
	return entry.module === 'ExceptionsHandler' || entry.module === 'RpcExceptionsHandler'
		? {module: entry.module, ...exceptionFields(entry.err)}
		: entry;
}

export function monitorProcessExceptions() {
	const log = (reason: unknown) => {
		// Fatal events must reach Docker stdout before the runtime exits.
		writeFileSync(process.stdout.fd, JSON.stringify({
			'@timestamp': new Date().toISOString(),
			level: 'ERROR',
			service: 'cowork-github',
			module: 'runtime',
			...exceptionFields(reason),
		}) + '\n');
	};

	process.on('uncaughtExceptionMonitor', log);
	// Bun reports rejected promises separately from uncaughtExceptionMonitor.
	process.on('unhandledRejection', reason => {
		log(reason);
		process.exit(1);
	});
}
