import {type KafkaContext} from '@nestjs/microservices';

// Kafka offset은 int64 문자열이라 Number로 계산하면 2^53 이상에서 정밀도를 잃는다.
export async function commitKafkaOffset(context: KafkaContext): Promise<void> {
	const message = context.getMessage();
	await context.getConsumer().commitOffsets([
		{
			topic: context.getTopic(),
			partition: context.getPartition(),
			offset: (BigInt(message.offset) + 1n).toString(),
		},
	]);
}
