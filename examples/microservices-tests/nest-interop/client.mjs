// A NestJS client: sends `sum` to a Kest TCP server and prints the answer as JSON. Called by NestJsInteropTest.
import 'reflect-metadata'
import { ClientProxyFactory, Transport } from '@nestjs/microservices'
import { firstValueFrom } from 'rxjs'

const port = Number(process.argv[2])
const client = ClientProxyFactory.create({ transport: Transport.TCP, options: { host: '127.0.0.1', port } })
await client.connect()
const sum = await firstValueFrom(client.send('sum', [1, 2, 3]))
console.log(JSON.stringify({ sum }))
await client.close()
