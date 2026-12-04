// A NestJS TCP microservice: answers the `sum` pattern. Kest's client calls it in NestJsInteropTest.
import 'reflect-metadata'
import { NestFactory } from '@nestjs/core'
import { Controller, Module } from '@nestjs/common'
import { MessagePattern, Transport } from '@nestjs/microservices'

class SumController {
  sum(numbers) { return numbers.reduce((a, b) => a + b, 0) }
}
// Decorators applied as functions, so the file is plain JavaScript.
MessagePattern('sum')(SumController.prototype, 'sum', Object.getOwnPropertyDescriptor(SumController.prototype, 'sum'))
Controller()(SumController)

class AppModule {}
Module({ controllers: [SumController] })(AppModule)

const port = Number(process.argv[2])
const app = await NestFactory.createMicroservice(AppModule, { transport: Transport.TCP, options: { host: '127.0.0.1', port } })
await app.listen()
console.log('listening')
