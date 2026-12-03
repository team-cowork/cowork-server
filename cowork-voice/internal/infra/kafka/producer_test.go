package kafka

import (
	"testing"
	"time"

	"github.com/segmentio/kafka-go"

	"github.com/cowork/cowork-voice/internal/config"
)

func TestNewProducerWriterSettings(t *testing.T) {
	t.Parallel()

	producer := NewProducer(config.KafkaSecurity{}, "localhost:9092", "unused", 5000)
	t.Cleanup(func() { _ = producer.Close() })

	if got, want := producer.writer.BatchTimeout, 10*time.Millisecond; got != want {
		t.Fatalf("BatchTimeout = %v, want %v", got, want)
	}
	if got, want := producer.writer.RequiredAcks, kafka.RequireAll; got != want {
		t.Fatalf("RequiredAcks = %v, want %v", got, want)
	}
}
