import {Module as nestModule} from '@nestjs/common';
import {KafkaProducerService} from './kafka-producer.service.js';

@nestModule({
	providers: [KafkaProducerService],
	exports: [KafkaProducerService],
})
export class KafkaProducerModule {}
