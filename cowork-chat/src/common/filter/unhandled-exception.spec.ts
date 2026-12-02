import {exceptionFields, formatExceptionLog} from './unhandled-exception.js';

describe('unhandled exception logs', () => {
	it('uses the error class even when the stack starts with Error', () => {
		class StorageError extends Error {}
		const error = new StorageError('private detail');
		const fields = formatExceptionLog({module: 'WsExceptionsHandler', err: error});
		expect(fields).toHaveProperty('exception_type', 'StorageError');
		expect(fields).toHaveProperty('stack_trace', error.stack);
	});

	it('groups thrown strings without using their contents as the alert label', () => {
		expect(exceptionFields('private detail')).toHaveProperty('exception_type', 'NonErrorThrown');
	});

	it('keeps handled errors out of the exception alert', () => {
		const entry = {module: 'Worker', err: new Error('will retry')};
		expect(formatExceptionLog(entry)).toBe(entry);
	});
});
