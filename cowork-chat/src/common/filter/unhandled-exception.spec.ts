import {exceptionFields, formatExceptionLog} from './unhandled-exception.js';

describe('unhandled exception logs', () => {
	it('uses the error class even when the stack starts with Error', () => {
		class StorageError extends Error {}
		const cause = new Error('connection refused');
		const error = Object.freeze(new StorageError('query failed', {cause}));
		const fields = formatExceptionLog({module: 'WsExceptionsHandler', err: error});
		expect(fields).toHaveProperty('exception_type', 'StorageError');
		expect(fields).toHaveProperty('stack_trace', expect.stringContaining('query failed'));
		expect(fields).toHaveProperty('stack_trace', expect.stringContaining('caused by: Error: connection refused'));
	});

	it('preserves the available stack when the cause is unreadable', () => {
		const error = Object.defineProperty(new Error('query failed'), 'cause', {
			get() {
				throw new Error('cause unavailable');
			},
		});
		expect(exceptionFields(error)).toHaveProperty('stack_trace', error.stack);
	});

	it('groups thrown strings without using their contents as the alert label', () => {
		expect(exceptionFields('private detail')).toHaveProperty('exception_type', 'NonErrorThrown');
	});

	it('keeps handled errors out of the exception alert', () => {
		const entry = {module: 'Worker', err: new Error('will retry')};
		expect(formatExceptionLog(entry)).toBe(entry);
	});
});
