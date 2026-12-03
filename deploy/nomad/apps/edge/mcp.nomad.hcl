variable "image" {
  type = string
  validation {
    condition     = regex_replace(var.image, "^.+@sha256:[0-9a-f]{64}$", "") == ""
    error_message = "Use an immutable application image digest."
  }
}

variable "runtime_env" {
  type = map(string)
}

variable "secret_version" {
  type = number
  validation {
    condition     = var.secret_version >= 1 && floor(var.secret_version) == var.secret_version
    error_message = "Pin a positive Vault KV version."
  }
}

variable "envoy_image" {
  type = string
}

variable "vault_mount" {
  type    = string
  default = "secret"
}

job "cowork-mcp" {
  datacenters = ["gsm"]
  namespace   = "default"
  type        = "service"

  constraint {
    attribute = "${meta.cowork_vm}"
    value     = "gateway"
  }

  group "app" {
    network {
      mode = "cni/cowork"
      port "http" {
        static       = 21002
        to           = 8080
        host_network = "private"
      }
    }

    update {
      max_parallel      = 1
      min_healthy_time  = "15s"
      healthy_deadline  = "5m"
      progress_deadline = "10m"
    }

    service {
      name         = "cowork-mcp"
      provider     = "consul"
      port         = "8080"
      address_mode = "alloc"
      tags         = ["cowork", "application"]

      identity {
        aud = ["consul.io"]
        ttl = "1h"
      }

      check {
        name     = "readiness"
        type     = "http"
        path     = "/health"
        port     = "http"
        interval = "10s"
        timeout  = "3s"
      }

      connect {
        sidecar_service {
          proxy {
            upstreams {
              destination_name   = "cowork-gateway"
              local_bind_port    = 18080
              local_bind_address = "127.0.0.1"
            }
          }
        }
        sidecar_task {
          config {
            image = var.envoy_image
          }
          resources {
            cpu    = 100
            memory = 128
          }
        }
      }
    }

    task "app" {
      driver       = "docker"
      kill_timeout = "30s"
      env          = var.runtime_env

      config {
        image = var.image
        ports = ["http"]
      }

      resources {
        cpu        = 100
        memory     = 64
        memory_max = 128
      }

      identity {
        name = "vault_default"
        aud  = ["vault.io"]
        ttl  = "1h"
      }

      vault {
        role         = "cowork-mcp"
        env          = false
        disable_file = true
        change_mode  = "noop"
      }

      template {
        data                 = <<-ENV
{{ with secret "${var.vault_mount}/data/nomad/apps/mcp?version=${var.secret_version}" }}
{{ range $key, $value := .Data.data }}
{{ $key }}={{ $value | toJSON }}
{{ end }}
{{ end }}
ENV
        destination          = "secrets/runtime.env"
        env                  = true
        perms                = "0600"
        change_mode          = "restart"
        error_on_missing_key = true
      }

      logs {
        max_files     = 3
        max_file_size = 10
      }
    }
  }
}
