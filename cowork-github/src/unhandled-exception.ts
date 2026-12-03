import {writeFileSync} from 'node:fs';
import process from 'node:process';
import {stdSerializers} from 'pino';

const exceptionType = 'exception_type';
const stackTrace = 'stack_trace';

function exceptionStack(error: Error) {
	try {
		// Pino tags its input while serializing. Only pass the fields needed for the cause chain.
		const {name, message, stack, cause} = error;
		return stdSerializers.err({
			name, message, stack, cause,
		}).stack;
	} catch {
		// A custom cause accessor can throw while the original stack is still available.
		return error.stack;
	}
}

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
		[stackTrace]: exceptionStack(reason),
		message: reason.message,
	};
}

export function formatExceptionLog(entry: Record<string, unknown>) {
	return entry.module === 'ExceptionsHandler' || entry.module === 'RpcExceptionsHandler'
		? {module: entry.module, ...exceptionFields(entry.err)}
		: entry;
}

export function monitorProcessExceptions() {
	const didWriteFatalLog = (reason: unknown): boolean => {
		// Fatal events must reach Docker stdout before the runtime exits.
		const line = JSON.stringify({
			'@timestamp': new Date().toISOString(),
			level: 'ERROR',
			service: 'cowork-github',
			module: 'runtime',
			...exceptionFields(reason),
		}) + '\n';
		for (const fd of [process.stdout.fd, process.stderr.fd]) {
			try {
				writeFileSync(fd, line);
				return true;
			} catch {
				// Try the other Docker stream if the first write fails.
			}
		}

		return false;
	};

	process.on('uncaughtExceptionMonitor', reason => {
		// Bun's default fatal handler can block printing to a full stderr.
		if (!didWriteFatalLog(reason)) {
			process.exit(1);
		}
	});
	// Bun reports rejected promises separately from uncaughtExceptionMonitor.
	process.on('unhandledRejection', reason => {
		didWriteFatalLog(reason);
		process.exit(1);
	});
}
