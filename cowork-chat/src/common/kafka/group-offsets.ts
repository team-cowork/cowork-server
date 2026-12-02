import {
	createAPI,
	protocolAPIsByName,
	ProtocolError,
	Writer,
} from '@platformatic/kafka';
import {type Nullable} from '../type/nullable.js';

export type PartitionOffset = {partition: number; offset: bigint};
type GroupMember = {groupId: string; generationId: number; memberId: string; groupInstanceId: Nullable<string>};

function checkError(code: number): void {
	if (code !== 0) {
		throw new ProtocolError(code);
	}
}

// Platformatic 2.19 implements these APIs through v9. Version 10 addresses the topic by UUID.
function writeCommit(member: GroupMember, topicId: string, offsets: PartitionOffset[]): Writer {
	return Writer.create()
		.appendString(member.groupId)
		.appendInt32(member.generationId)
		.appendString(member.memberId)
		.appendString(member.groupInstanceId)
		.appendArray([topicId], (topic, id) => {
			topic.appendUUID(id).appendArray(offsets, (entry, {partition, offset}) => {
				entry.appendInt32(partition).appendInt64(offset).appendInt32(-1).appendString(null);
			});
		})
		.appendTaggedFields();
}

export const commitByTopicId = createAPI(protocolAPIsByName.OffsetCommit, 10, writeCommit, (_correlation, _key, _version, reader) => {
	reader.readInt32(); // Throttle time.
	reader.readArray(topic => {
		topic.readUUID();
		topic.readArray(entry => {
			entry.readInt32(); // Partition index.
			checkError(entry.readInt16());
		});
	});
	reader.readTaggedFields();
});

function writeOffsetFetch(groupId: string, topicId: string, partitions: number[]): Writer {
	return Writer.create()
		.appendArray([groupId], (group, id) => {
			group.appendString(id).appendString(null).appendInt32(-1); // Classic group offset lookup.
			group.appendArray([topicId], (topic, uuid) => {
				topic.appendUUID(uuid).appendArray(partitions, (entry, partition) => {
					entry.appendInt32(partition);
				}, true, false);
			});
		})
		.appendBoolean(false)
		.appendTaggedFields();
}

export const fetchByTopicId = createAPI(protocolAPIsByName.OffsetFetch, 10, writeOffsetFetch, (_correlation, _key, _version, reader) => {
	reader.readInt32(); // Throttle time.
	const groups = reader.readMap(group => {
		const groupId = group.readString();
		const topics = group.readMap(topic => {
			const topicId = topic.readUUID();
			const offsets = topic.readMap(entry => {
				const partition = entry.readInt32();
				const offset = entry.readInt64();
				entry.readInt32(); // Committed leader epoch.
				entry.readNullableString(); // Offset metadata.
				checkError(entry.readInt16());
				return [partition, offset];
			});
			return [topicId, offsets];
		});
		checkError(group.readInt16());
		return [groupId, topics];
	});
	reader.readTaggedFields();
	return groups;
});
