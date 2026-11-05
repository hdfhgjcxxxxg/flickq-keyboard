#include <cstdint>
#include <cstddef>
#include <cctype>
const uint32_t O=2166136261u,P=16777619u;
uint32_t b(uint32_t h,uint8_t c){return(h^c)*P;}
bool word(const char*s,size_t n){for(size_t i=0;i<n;){uint32_t c=(uint8_t)s[i++];if(c>=192&&c<224&&i<n)c=((c&31)<<6)|((uint8_t)s[i++]&63);else if(c>=224&&c<240&&i+1<n){c=((c&15)<<12)|(((uint8_t)s[i]&63)<<6)|((uint8_t)s[i+1]&63);i+=2;}else if(c>=240&&i+2<n){c=((c&7)<<18)|(((uint8_t)s[i]&63)<<12)|(((uint8_t)s[i+1]&63)<<6)|((uint8_t)s[i+2]&63);i+=3;}if((c>=48&&c<=57)||(c>=65&&c<=90)||(c>=97&&c<=122)||(c>=0x3041&&c<=0x3096)||(c>=0x30a1&&c<=0x30fa)||(c>=0x3400&&c<=0x9fff)||(c>=0x20000&&c<=0x3134f))return true;}return false;}
extern "C" uint64_t train(uint32_t*t,uint64_t*z,unsigned bits,const uint16_t*s,size_t n,const char*w,size_t len){size_t B=1u<<bits;uint32_t mask=B-1;
for(size_t i=0;i<n;i++){uint32_t h=O;for(unsigned k=0;k<5&&i+k<n;k++){uint16_t c=s[i+k];h=b(b(h,c&255),c>>8);if(k>=1){auto&v=t[(k-1)*B+(h&mask)];if(v!=UINT32_MAX)v++;z[k-1]++;}}}
uint32_t prev[2]={0,0};unsigned have=0;uint64_t count=0;
for(size_t pos=0;pos<len;){while(pos<len&&isspace((unsigned char)w[pos]))pos++;size_t start=pos;while(pos<len&&!isspace((unsigned char)w[pos]))pos++;size_t m=pos-start;if(!m)continue;if(!word(w+start,m)){have=0;continue;}uint32_t h=O;for(size_t j=start;j<pos;j++)h=b(h,(uint8_t)w[j]);uint32_t ids[3]={h,prev[0],prev[1]};for(unsigned order=1;order<=3&&order<=have+1;order++){uint32_t q=O;for(int j=order-1;j>=0;j--)for(unsigned k=0;k<4;k++)q=b(q,(ids[j]>>(8*k))&255);auto&v=t[(3+order)*B+(q&mask)];if(v!=UINT32_MAX)v++;z[3+order]++;}prev[1]=prev[0];prev[0]=h;if(have<2)have++;count++;}return count;}
