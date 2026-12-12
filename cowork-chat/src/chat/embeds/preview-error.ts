type PreviewStage = 'queue' | 'url' | 'dns' | 'redirect' | 'request' | 'response' | 'metadata' | 'cache' | 'update' | 'storage' | 'broadcast';

const identifier = /^[A-Za-z]\w{0,79}$/v;

export class PreviewError extends Error {
	constructor(readonly stage: PreviewStage, reason: string) {
		super(reason);
		this.name = 'PreviewError';
	}
}

function systemCode(error: unknown): string | undefined {
	if (typeof error !== 'object' || error === null || !('code' in error)) {
		return undefined;
	}

	const {code} = error;
	if (typeof code === 'number' && Number.isSafeInteger(code) && !(error instanceof DOMException)) {
		return String(code);
	}

	return typeof code === 'string' && identifier.test(code) ? code : undefined;
}

export function asPreviewError(stage: PreviewStage, error: unknown): PreviewError {
	if (error instanceof PreviewError) {
		return error;
	}

	const name = error instanceof Error && identifier.test(error.name) ? error.name : 'unknown_error';
	const code = systemCode(error instanceof Error ? error.cause : undefined) ?? systemCode(error);
	return new PreviewError(stage, code ?? name);
}
