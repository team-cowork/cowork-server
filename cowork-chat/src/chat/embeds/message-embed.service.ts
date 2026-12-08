import {setImmediate} from 'node:timers/promises';
import {isDeepStrictEqual} from 'node:util';
import {
	forwardRef,
	Inject as inject,
	Injectable as injectable,
	Logger,
} from '@nestjs/common';
import {CHAT_SOCKET_SERVER, type ChatSocketServerProvider} from '../chat-socket-server.token.js';
import {MessageRepository} from '../repository/message.repository.js';
import {type MessageDocument} from '../schema/message.schema.js';
import {ChannelMessageReadAccessService} from '../service/channel-message-read-access.service.js';
import {LinkPreviewService} from './link-preview.service.js';
import {extractPreviewUrls} from './preview-metadata.js';

type PreviewMessage = Pick<MessageDocument, '_id' | 'channelId' | 'content'>;

@injectable()
export class MessageEmbedService {
	private readonly logger = new Logger(MessageEmbedService.name);

	constructor(
		private readonly previews: LinkPreviewService,
		private readonly messages: MessageRepository,
		private readonly access: ChannelMessageReadAccessService,
		@inject(forwardRef(() => CHAT_SOCKET_SERVER)) private readonly gateway: ChatSocketServerProvider,
	) {}

	schedule(message: PreviewMessage, previousContent = ''): void {
		void setImmediate().then(async () => this.update(message, previousContent)).catch(() => {
			this.logger.warn(`Failed to update message embeds messageId=${message._id.toString()}`);
		});
	}

	async update(message: PreviewMessage, previousContent: string): Promise<void> {
		const urls = extractPreviewUrls(message.content);
		if (isDeepStrictEqual(urls, extractPreviewUrls(previousContent))) {
			return;
		}

		const results = await Promise.all(urls.map(async url => this.previews.get(url)));
		const embeds = results.filter(embed => embed !== null);
		const messageId = message._id.toString();
		const persist = async (content: string): Promise<void> => {
			const result = await this.messages.updateEmbeds(messageId, content, embeds);
			if (result.matchedCount > 0) {
				if (result.modifiedCount > 0) {
					await this.access.emitToReadableChannelUsers(this.gateway.server, message.channelId, {
						event: 'message:embeds:updated', payload: {messageId, embeds},
					});
				}

				return;
			}

			const latest = await this.messages.findById(messageId);
			if (!latest || latest.content === content || !isDeepStrictEqual(urls, extractPreviewUrls(latest.content))) {
				return;
			}

			await persist(latest.content);
		};

		await persist(message.content);
	}
}
