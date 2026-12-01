import type {KafkaContext} from '@nestjs/microservices';
import {commitKafkaOffset} from './commit-kafka-offset.js';

describe('commitKafkaOffset', () => {
	it('Number 정밀도를 넘는 offset도 다음 offset으로 정확히 commit한다', async () => {
		const commitOffsets = jest.fn();
		const context = {
			getMessage: () => ({offset: '9007199254740993'}),
			getConsumer: () => ({commitOffsets}),
			getTopic: () => 'topic',
			getPartition: () => 2,
		} as unknown as KafkaContext;

		await commitKafkaOffset(context);

		expect(commitOffsets).toHaveBeenCalledWith([{topic: 'topic', partition: 2, offset: '9007199254740994'}]);
	});
});
